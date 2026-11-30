use super::*;
use serde_json::json;

struct Fake {
    task: RemoteTask,
    reads: usize,
    downloads: usize,
    fail_download: bool,
}
impl Fake {
    fn new() -> Self {
        Self {
            task: RemoteTask {
                job_id: "gen_123456".into(),
                gen_id: None,
                status: "completed".into(),
                url: Some("https://example.invalid/original".into()),
                cost: Some(4.5),
            },
            reads: 0,
            downloads: 0,
            fail_download: false,
        }
    }
}
impl Provider for Fake {
    fn status(&mut self, _: &RemoteTask) -> AppResult<RemoteTask> {
        self.reads += 1;
        Ok(self.task.clone())
    }
    fn download(&mut self, url: &str) -> AppResult<Vec<u8>> {
        assert_eq!(url, "https://example.invalid/original");
        self.downloads += 1;
        if self.fail_download {
            return Err("download_failed".into());
        }
        imaging::png_bytes(&image::DynamicImage::new_rgb8(256, 256))
    }
}
fn record(fake: &Fake) -> Record {
    Record {
        schema: 5,
        provider: "polza".into(),
        id: format!("r_{}", uuid::Uuid::new_v4()),
        description: "Friends".into(),
        created_at: chrono::Utc::now().to_rfc3339(),
        consent: Consent::Automatic { max_cost: 4.5 },
        state: WorkState::Submitted {
            remote: fake.task.clone(),
        },
        last_error: None,
    }
}

#[test]
fn finished_original_is_saved_and_no_incomplete_image_reaches_ui() {
    let dir = tempfile::tempdir().unwrap();
    let engine = Engine::new(dir.path().into()).unwrap();
    let mut fake = Fake::new();
    let mut record = record(&fake);
    let mut updates = Vec::new();
    let job = engine
        .run_record(&mut record, &mut fake, &mut |job| updates.push(job))
        .unwrap();
    assert_eq!(job.stage, Stage::Completed);
    assert!(job.image_path.unwrap().is_file());
    assert!(
        updates
            .iter()
            .filter(|job| job.stage != Stage::Completed)
            .all(|job| job.image_path.is_none())
    );
    assert_eq!(fake.downloads, 1);
    let reads = fake.reads;
    engine
        .run_record(&mut record, &mut fake, &mut |_| {})
        .unwrap();
    assert_eq!(fake.downloads, 1);
    assert_eq!(fake.reads, reads);
}

#[test]
fn submit_uncertainty_survives_restart_and_cannot_poll_or_replay() {
    let dir = tempfile::tempdir().unwrap();
    let mut fake = Fake::new();
    let id;
    {
        let engine = Engine::new(dir.path().into()).unwrap();
        let mut record = record(&fake);
        id = record.id.clone();
        record.state = WorkState::Submitting {
            client_ref: "persistent-client-reference".into(),
        };
        engine.store.save(&record).unwrap();
    }
    let engine = Engine::new(dir.path().into()).unwrap();
    let mut record = engine.store.read(&id).unwrap();
    assert_eq!(record.last_error.as_deref(), Some("submit_uncertain"));
    for _ in 0..2 {
        assert_eq!(
            engine
                .run_record(&mut record, &mut fake, &mut |_| {})
                .unwrap_err(),
            "submit_uncertain"
        );
    }
    assert!(matches!(
        engine.store.read(&id).unwrap().state,
        WorkState::Submitting { .. }
    ));
    assert_eq!(fake.reads, 0);
    assert_eq!(fake.downloads, 0);
}

#[test]
fn interrupted_download_recovers_known_original_after_restart() {
    let dir = tempfile::tempdir().unwrap();
    let mut fake = Fake::new();
    fake.fail_download = true;
    let mut record = record(&fake);
    {
        let engine = Engine::new(dir.path().into()).unwrap();
        assert_eq!(
            engine
                .run_record(&mut record, &mut fake, &mut |_| {})
                .unwrap_err(),
            "download_failed"
        );
        assert!(matches!(
            engine.store.read(&record.id).unwrap().state,
            WorkState::Unlocked { .. }
        ));
    }
    fake.fail_download = false;
    let engine = Engine::new(dir.path().into()).unwrap();
    let mut record = engine.store.read(&record.id).unwrap();
    assert_eq!(
        engine
            .run_record(&mut record, &mut fake, &mut |_| {})
            .unwrap()
            .stage,
        Stage::Completed
    );
    assert_eq!(fake.reads, 1);
    assert_eq!(fake.downloads, 2);
}

#[test]
fn obsolete_jobs_never_contact_the_replacement_provider_but_local_art_survives() {
    let dir = tempfile::tempdir().unwrap();
    let engine = Engine::new(dir.path().into()).unwrap();
    let mut fake = Fake::new();
    let mut record = record(&fake);
    record.provider = "legacy".into();
    record.schema = 4;
    assert_eq!(record.public().cost, None);
    assert_eq!(record.public().stage, Stage::Failed);
    assert_eq!(record.public().error.as_deref(), Some("legacy_job"));
    assert_eq!(
        engine
            .run_record(&mut record, &mut fake, &mut |_| {})
            .unwrap_err(),
        "legacy_job"
    );
    assert_eq!(fake.reads, 0);
    let original = dir.path().join("outputs").join("old.png");
    std::fs::write(
        &original,
        imaging::png_bytes(&image::DynamicImage::new_rgb8(256, 256)).unwrap(),
    )
    .unwrap();
    record.state = WorkState::Complete {
        remote: None,
        path: original,
    };
    engine.store.save(&record).unwrap();
    assert_eq!(
        engine
            .run_record(&mut record, &mut fake, &mut |_| {})
            .unwrap()
            .stage,
        Stage::Completed
    );
    assert!(!engine.load_image(&record.id).unwrap().is_empty());
    assert_eq!(fake.reads, 0);
    assert_eq!(fake.downloads, 0);
}

#[test]
fn schema_four_records_without_provider_are_imported_as_legacy() {
    let dir = tempfile::tempdir().unwrap();
    std::fs::create_dir_all(dir.path().join("jobs")).unwrap();
    let mut value = serde_json::to_value(record(&Fake::new())).unwrap();
    value["schema"] = json!(4);
    value.as_object_mut().unwrap().remove("provider");
    let id = value["id"].as_str().unwrap().to_string();
    std::fs::write(
        dir.path().join("jobs").join(format!("{id}.json")),
        value.to_string(),
    )
    .unwrap();
    let engine = Engine::new(dir.path().into()).unwrap();
    assert_eq!(engine.store.read(&id).unwrap().provider, "legacy");
}

#[test]
fn store_is_exclusive_and_export_cannot_read_an_unrelated_file() {
    let dir = tempfile::tempdir().unwrap();
    let engine = Engine::new(dir.path().into()).unwrap();
    assert!(matches!(Engine::new(dir.path().into()), Err(code) if code=="already_running"));
    let outside = dir.path().join("private.png");
    std::fs::write(&outside, b"private").unwrap();
    assert!(engine.store.image_path(&outside).is_err());
}

#[test]
fn every_character_reference_decodes_and_is_named_in_prompt() {
    prompts::reference_smoke_test().unwrap();
    for name in ["momonga", "rakko", "kurimanju", "shisa", "furuhonya"] {
        let request = GenerateRequest {
            description: "A picnic".into(),
            character: name.into(),
            ..Default::default()
        };
        let (prompt, refs) = prompts::prepare(&request).unwrap();
        assert_eq!(refs.len(), 1);
        assert!(prompt.to_lowercase().contains(name));
        assert!(prompt.contains("Never copy labels"));
    }
}

#[test]
fn eight_photos_and_custom_reference_stay_in_order_under_ten_inputs() {
    let dir = tempfile::tempdir().unwrap();
    let file = dir.path().join("photo.png");
    std::fs::write(
        &file,
        imaging::png_bytes(&image::DynamicImage::new_rgb8(256, 256)).unwrap(),
    )
    .unwrap();
    let request = GenerateRequest {
        mode: "photo".into(),
        description: "Together".into(),
        photos: vec![file.clone(); 8],
        custom_reference: Some(file),
        full_creature: true,
        ..Default::default()
    };
    let (_, count) = prompts::quote_input(&request).unwrap();
    let (prompt, refs) = prompts::prepare(&request).unwrap();
    assert_eq!(count, 10);
    assert_eq!(refs.len(), 10);
    assert!(refs[..8].iter().all(|item| item == &refs[0]));
    assert_eq!(refs[0], refs[9]);
    assert!(prompt.contains("Images 1 through 8"));
    assert!(prompt.contains("Images 9 through 9"));
    assert!(prompt.contains("NON-HUMAN"));
}

#[test]
fn old_skill_property_is_ignored_without_injecting_workflow_guidance() {
    let request = GenerateRequest {
        description: "Tea with friends".into(),
        ..Default::default()
    };
    let baseline = prompts::build_prompt(&request, 3).unwrap();
    let mut old = serde_json::to_value(request).unwrap();
    old["skill"] = json!("sticker");
    let restored: GenerateRequest = serde_json::from_value(old).unwrap();
    assert_eq!(prompts::build_prompt(&restored, 3).unwrap(), baseline);
    assert!(
        serde_json::to_value(restored)
            .unwrap()
            .get("skill")
            .is_none()
    );
}

#[test]
fn noisy_source_photo_is_bounded_for_inline_media_body() {
    let mut seed = 81u32;
    let image = image::RgbImage::from_fn(1600, 1200, |_, _| {
        image::Rgb(std::array::from_fn(|_| {
            seed ^= seed << 13;
            seed ^= seed >> 17;
            seed ^= seed << 5;
            seed as u8
        }))
    });
    let original = imaging::png_bytes(&image::DynamicImage::ImageRgb8(image)).unwrap();
    assert!(original.len() > 4 * 1024 * 1024);
    let prepared = imaging::prepare_bytes(&original).unwrap();
    assert!(prepared.starts_with("data:image/jpeg;base64,"));
    assert!(imaging::data_bytes(&prepared).unwrap().len() <= imaging::MAX_REFERENCE_IMAGE_BYTES);
}

#[test]
fn small_references_are_not_needlessly_enlarged_to_2048() {
    let source = imaging::png_bytes(&image::DynamicImage::new_rgb8(256, 320)).unwrap();
    let prepared = imaging::prepare_bytes(&source).unwrap();
    let decoded = imaging::decode(&imaging::data_bytes(&prepared).unwrap()).unwrap();
    assert_eq!((decoded.width(), decoded.height()), (256, 320));
}

#[test]
fn invalid_photos_or_options_fail_before_any_generation() {
    let mut request = GenerateRequest {
        mode: "photo".into(),
        ..Default::default()
    };
    assert_eq!(request.validate().unwrap_err(), "photos_required");
    request.photos = vec!["nonexistent.png".into(); 9];
    assert_eq!(request.validate().unwrap_err(), "too_many_photos");
    request.photos.truncate(1);
    request.strength = f32::NAN;
    assert_eq!(request.validate().unwrap_err(), "invalid_settings");
}
