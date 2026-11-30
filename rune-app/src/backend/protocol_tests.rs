use super::*;
use std::{
    io::{Read, Write},
    net::{TcpListener, TcpStream},
    sync::{Arc, Mutex},
    thread,
    time::{Duration, Instant},
};

fn model() -> Value {
    json!({"id":MODEL,"top_provider":{"name":"mie","pricing":{"currency":"RUB","tiers":[
        {"conditions":[],"cost_rub":"6.75000000"},
        {"conditions":["image_resolution=1K"],"cost_rub":"3.00000000"},
        {"conditions":["image_resolution=2K"],"cost_rub":"4.50000000"},
        {"conditions":["image_resolution=4K"],"cost_rub":"6.75000000"}
    ]}}})
}

fn task() -> RemoteTask {
    RemoteTask {
        job_id: "gen_123456789".into(),
        gen_id: None,
        status: "queued".into(),
        url: None,
        cost: Some(4.5),
    }
}

#[test]
fn live_catalog_tier_is_selected_in_rubles_and_rejects_token_fallbacks() {
    for (resolution, expected) in [("1K", 3.0), ("2K", 4.5), ("4K", 6.75)] {
        let price = parse_price(&model(), resolution).unwrap();
        assert_eq!(price.rub, expected);
        assert_eq!(price.provider, "mie");
    }
    let mut changed = model();
    changed["top_provider"]["pricing"]["tiers"][2]["cost_rub"] = json!("5.50000000");
    assert_eq!(parse_price(&changed, "2K").unwrap().rub, 5.5);
    changed["top_provider"]["pricing"] =
        json!({"currency":"RUB","prompt":"0.1","completion":"0.2"});
    assert_eq!(parse_price(&changed, "2K").unwrap_err(), "unknown_price");
    assert_eq!(
        parse_price(&json!({"id":"other"}), "2K").unwrap_err(),
        "model_unavailable"
    );
}

#[test]
fn balance_uses_available_decimal_not_amount_or_reserved_money() {
    assert_eq!(
        parse_balance(&json!({"amount":"50.50","available":"37.25","reservedAmount":"13.25"}))
            .unwrap(),
        37.25
    );
    assert_eq!(parse_balance(&json!({"available":0})).unwrap(), 0.0);
    for value in [
        json!({"amount":"10"}),
        json!({"available":"NaN"}),
        json!({"available":-1}),
        json!({}),
    ] {
        assert_eq!(parse_balance(&value).unwrap_err(), "balance_unavailable");
    }
}

#[test]
fn text_and_photo_payloads_use_same_real_model_with_inline_reference_order() {
    let price = parse_price(&model(), "2K").unwrap();
    let references = vec![
        "data:image/png;base64,YQ==".into(),
        "data:image/jpeg;base64,Yg==".into(),
    ];
    let value = submission_body(
        "A scene",
        &references,
        "3:4",
        "2K",
        "client-test",
        4.5,
        &price,
    )
    .unwrap();
    assert_eq!(value["model"], MODEL);
    assert_eq!(value["async"], true);
    assert_eq!(value["input"]["image_resolution"], "2K");
    assert_eq!(value["input"]["aspect_ratio"], "3:4");
    assert_eq!(value["input"]["output_format"], "png");
    assert_eq!(
        value["input"]["images"][0],
        json!({"type":"base64","data":references[0]})
    );
    assert_eq!(value["input"]["images"][1]["data"], references[1]);
    assert_eq!(value["provider"]["only"], json!(["mie"]));
    assert_eq!(value["provider"]["allow_fallbacks"], false);
    assert_eq!(value["provider"]["max_price"]["image"], 4.5);
    assert_eq!(value["provider"]["max_price"]["request"], 4.5);
    assert_eq!(
        submission_body("A scene", &references, "3:4", "2K", "c", 4.0, &price).unwrap_err(),
        "price_changed"
    );
    let text = submission_body("A scene", &[], "1:1", "2K", "c", 4.5, &price).unwrap();
    assert_eq!(text["input"]["images"], json!([]));
}

#[test]
fn completed_status_returns_original_url_and_actual_cost() {
    let result = parse_task(&json!({"id":"gen_123456789","model":MODEL,"status":"completed","data":{"url":"https://cdn.polza.ai/original.png"},"usage":{"cost_rub":"4.25"}}), &task()).unwrap();
    assert_eq!(result.status, "completed");
    assert_eq!(
        result.url.as_deref(),
        Some("https://cdn.polza.ai/original.png")
    );
    assert_eq!(result.cost, Some(4.25));
    assert_eq!(
        parse_task(&json!({"status":"pending"}), &task())
            .unwrap()
            .status,
        "queued"
    );
    assert_eq!(
        parse_task(&json!({"status":"processing"}), &task())
            .unwrap()
            .status,
        "running"
    );
    assert_eq!(
        parse_task(&json!({"status":"cancelled"}), &task())
            .unwrap()
            .status,
        "failed"
    );
    assert_eq!(
        parse_task(&json!({"status":"completed","model":"another"}), &task()).unwrap_err(),
        "wrong_model"
    );
    assert_eq!(
        parse_task(&json!({"id":"gen_another","status":"pending"}), &task()).unwrap_err(),
        "provider_response"
    );
}

#[test]
fn private_urls_and_foreign_protocols_are_never_downloaded() {
    for url in [
        "http://cdn.polza.ai/x",
        "file:///C:/private",
        "https://localhost/x",
        "https://127.0.0.1/x",
        "https://10.1.2.3/x",
        "https://169.254.169.254/x",
        "https://user:password@cdn.polza.ai/x",
        "https://host.local/x",
        "https://[::1]/x",
        "https://cdn.polza.ai:8443/x",
    ] {
        assert!(media_url(url).is_err(), "{url}");
    }
    assert!(media_url("https://cdn.polza.ai/image.png?signature=abc").is_ok());
}

#[derive(Clone, Debug)]
struct Request {
    first_line: String,
    headers: String,
    body: Value,
}

fn read_request(stream: &mut TcpStream) -> Request {
    // Winsock may inherit the listener's nonblocking mode on accepted sockets.
    // Keep only accept nonblocking; HTTP request reads use a bounded timeout.
    stream.set_nonblocking(false).unwrap();
    stream
        .set_read_timeout(Some(Duration::from_secs(3)))
        .unwrap();
    let mut bytes = Vec::new();
    let mut buffer = [0u8; 4096];
    let split = loop {
        let n = stream.read(&mut buffer).unwrap();
        assert!(n > 0);
        bytes.extend_from_slice(&buffer[..n]);
        if let Some(position) = bytes.windows(4).position(|window| window == b"\r\n\r\n") {
            break position;
        }
    };
    let headers = String::from_utf8(bytes[..split].to_vec()).unwrap();
    let length = headers
        .lines()
        .find_map(|line| {
            line.to_lowercase()
                .strip_prefix("content-length:")
                .map(|value| value.trim().parse::<usize>().unwrap())
        })
        .unwrap_or(0);
    while bytes.len() - split - 4 < length {
        let n = stream.read(&mut buffer).unwrap();
        assert!(n > 0);
        bytes.extend_from_slice(&buffer[..n]);
    }
    Request {
        first_line: headers.lines().next().unwrap().into(),
        headers,
        body: serde_json::from_slice(&bytes[split + 4..]).unwrap_or(Value::Null),
    }
}

fn server(
    replies: Vec<(u16, Value)>,
) -> (
    RemoteClient,
    Arc<Mutex<Vec<Request>>>,
    thread::JoinHandle<()>,
) {
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    listener.set_nonblocking(true).unwrap();
    let mut client = RemoteClient::with_key("pza_test_credential_not_a_real_key").unwrap();
    client.test_endpoint = Some(format!("http://{}", listener.local_addr().unwrap()));
    let captured = Arc::new(Mutex::new(Vec::new()));
    let capture = captured.clone();
    let worker = thread::spawn(move || {
        let deadline = Instant::now() + Duration::from_secs(4);
        let mut index = 0;
        let mut quiet_until = None;
        loop {
            match listener.accept() {
                Ok((mut stream, _)) => {
                    let request = read_request(&mut stream);
                    capture.lock().unwrap().push(request);
                    let (status, body) = replies
                        .get(index)
                        .unwrap_or_else(|| replies.last().unwrap());
                    let body = body.to_string();
                    write!(stream,"HTTP/1.1 {status} Response\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",body.len()).unwrap();
                    index += 1;
                    if index >= replies.len() {
                        quiet_until = Some(Instant::now() + Duration::from_millis(150));
                    }
                }
                Err(error) if error.kind() == std::io::ErrorKind::WouldBlock => {
                    if quiet_until.is_some_and(|time| Instant::now() >= time)
                        || Instant::now() >= deadline
                    {
                        break;
                    }
                    thread::sleep(Duration::from_millis(5));
                }
                Err(error) => panic!("{error}"),
            }
        }
    });
    (client, captured, worker)
}

#[test]
fn real_http_paid_post_is_single_attempt_even_after_gateway_error() {
    let (client, captured, worker) = server(vec![(
        502,
        json!({"error":{"code":"BAD_GATEWAY","message":"untrusted secret message"}}),
    )]);
    let price = parse_price(&model(), "2K").unwrap();
    assert_eq!(
        client
            .submit("A scene", &[], "1:1", "2K", "client-id", 4.5, &price)
            .unwrap_err(),
        "submit_uncertain"
    );
    worker.join().unwrap();
    let requests = captured.lock().unwrap();
    assert_eq!(requests.len(), 1);
    assert_eq!(requests[0].first_line, "POST /v1/media HTTP/1.1");
    assert_eq!(requests[0].body["provider"]["only"], json!(["mie"]));
    assert!(
        requests[0]
            .headers
            .to_lowercase()
            .contains("authorization: bearer pza_test_credential_not_a_real_key")
    );
}

#[test]
fn real_http_read_retries_and_available_balance_remains_decimal() {
    let (client, captured, worker) = server(vec![
        (503, json!({})),
        (200, json!({"amount":"100","available":"99.25"})),
    ]);
    assert_eq!(client.balance().unwrap(), 99.25);
    worker.join().unwrap();
    assert_eq!(captured.lock().unwrap().len(), 2);
}

#[test]
fn immediate_result_parser_failure_still_preserves_task_id() {
    let (client, _, worker) = server(vec![(
        200,
        json!({"id":"aig_12345","status":"completed","data":{"unexpected":"future format"}}),
    )]);
    let result = client
        .submit(
            "A scene",
            &[],
            "1:1",
            "2K",
            "client-id",
            4.5,
            &parse_price(&model(), "2K").unwrap(),
        )
        .unwrap();
    worker.join().unwrap();
    assert_eq!(result.job_id, "aig_12345");
    assert_eq!(result.status, "queued");
}

#[test]
fn status_does_not_accept_path_traversal_or_legacy_identifiers() {
    for id in [
        "g_old",
        "../secret",
        "gen_../../secret",
        "gen_",
        "abc",
        "gen_test?key=x",
    ] {
        assert!(!valid_remote_id(id));
    }
    assert!(valid_remote_id("gen_1234567"));
    assert!(valid_remote_id("aig_test-123_456"));
}

#[test]
fn inline_original_is_bounded_decoded_and_normalized_to_png() {
    let bytes = imaging::png_bytes(&image::DynamicImage::new_rgb8(256, 320)).unwrap();
    let result = parse_task(
        &json!({"status":"completed","data":{"b64_json":STANDARD.encode(&bytes)}}),
        &task(),
    )
    .unwrap();
    assert!(
        result
            .url
            .as_ref()
            .unwrap()
            .starts_with("data:image/png;base64,")
    );
    let output = download(result.url.as_deref().unwrap()).unwrap();
    let decoded = imaging::decode(&output).unwrap();
    assert_eq!((decoded.width(), decoded.height()), (256, 320));
    assert!(inline_bytes("data:text/html;base64,YQ==").is_err());
    assert!(
        parse_task(
            &json!({"status":"completed","data":{"b64_json":"bm90IGFuIGltYWdl"}}),
            &task()
        )
        .is_err()
    );
    // Prefer an authenticated service's CDN URL over a redundant inline copy.
    let result = parse_task(
        &json!({"status":"completed","data":{"url":"https://cdn.polza.ai/a.png","b64_json":"bad"}}),
        &task(),
    )
    .unwrap();
    assert_eq!(result.url.as_deref(), Some("https://cdn.polza.ai/a.png"));
}
