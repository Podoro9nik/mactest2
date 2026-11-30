//! Polza's asynchronous Media API. Never retry a paid POST: the service does not
//! support idempotency keys. Only catalog, balance, status and image reads retry.
use super::{
    imaging,
    types::{AppResult, RemoteTask, valid_remote_id},
};
use base64::{Engine as _, engine::general_purpose::STANDARD};
use reqwest::{
    Method,
    blocking::Client,
    header::{HeaderMap, HeaderValue},
};
use serde_json::{Value, json};
use std::{io::Read, time::Duration};

pub const ENDPOINT: &str = "https://polza.ai/api";
pub const MODEL: &str = "google/gemini-nano-banana-2.1";
const MAX_JSON_BYTES: u64 = (imaging::MAX_BYTES * 4 / 3 + 1024 * 1024) as u64;
const MAX_SUBMIT_BYTES: usize = 40 * 1024 * 1024;

pub fn configured_key() -> AppResult<String> {
    crate::credentials::configured_key()
}

#[derive(Debug)]
pub(crate) struct Price {
    pub rub: f64,
    pub provider: String,
}

pub struct RemoteClient {
    http: Client,
    headers: HeaderMap,
    #[cfg(test)]
    test_endpoint: Option<String>,
}

impl RemoteClient {
    pub fn new() -> AppResult<Self> {
        let key = zeroize::Zeroizing::new(configured_key()?);
        Self::with_key(&key)
    }

    fn with_key(key: &str) -> AppResult<Self> {
        if key.trim().is_empty() {
            return Err("missing_key".into());
        }
        let mut headers = HeaderMap::new();
        let bearer = zeroize::Zeroizing::new(format!("Bearer {}", key.trim()));
        let mut authorization = HeaderValue::from_str(&bearer).map_err(|_| "auth")?;
        authorization.set_sensitive(true);
        headers.insert("authorization", authorization);
        headers.insert("accept", HeaderValue::from_static("application/json"));
        let http = Client::builder()
            .connect_timeout(Duration::from_secs(15))
            .timeout(Duration::from_secs(90))
            .redirect(reqwest::redirect::Policy::none())
            .build()
            .map_err(|_| "network")?;
        Ok(Self {
            http,
            headers,
            #[cfg(test)]
            test_endpoint: None,
        })
    }

    fn endpoint(&self) -> &str {
        #[cfg(test)]
        if let Some(endpoint) = &self.test_endpoint {
            return endpoint;
        }
        ENDPOINT
    }

    fn request(&self, method: Method, path: &str, body: Option<&Value>) -> AppResult<Value> {
        let paid = method == Method::POST;
        let body = body
            .map(serde_json::to_vec)
            .transpose()
            .map_err(|_| "invalid_settings")?;
        if body.as_ref().is_some_and(|b| b.len() > MAX_SUBMIT_BYTES) {
            return Err("upload_too_large".into());
        }
        let attempts = if paid { 1 } else { 3 };
        for attempt in 0..attempts {
            let mut request = self
                .http
                .request(method.clone(), format!("{}{path}", self.endpoint()))
                .headers(self.headers.clone());
            if let Some(bytes) = &body {
                request = request
                    .header("content-type", "application/json")
                    .body(bytes.clone());
            }
            let response = match request.send() {
                Ok(response) => response,
                Err(_) if !paid && attempt + 1 < attempts => {
                    retry_delay(attempt);
                    continue;
                }
                Err(_) => return Err(if paid { "submit_uncertain" } else { "network" }.into()),
            };
            let status = response.status().as_u16();
            if !paid && matches!(status, 429 | 500 | 502 | 503 | 504) && attempt + 1 < attempts {
                retry_delay(attempt);
                continue;
            }
            if !response.status().is_success() {
                // A gateway error or client timeout may have happened after creation.
                // Never repeat this request, even when the gateway suggests retrying.
                if paid && (status >= 500 || matches!(status, 408 | 409)) {
                    return Err("submit_uncertain".into());
                }
                let error: Value =
                    serde_json::from_reader(response.take(MAX_JSON_BYTES)).unwrap_or(Value::Null);
                return Err(provider_error(error["error"]["code"].as_str(), status));
            }
            let parsed = serde_json::from_reader(response.take(MAX_JSON_BYTES)).map_err(|_| {
                if paid {
                    "submit_uncertain"
                } else {
                    "provider_response"
                }
            })?;
            return Ok(parsed);
        }
        Err("network".into())
    }

    pub fn balance(&self) -> AppResult<f64> {
        parse_balance(&self.request(Method::GET, "/v2/balance", None)?)
    }

    pub fn quote(&self, resolution: &str) -> AppResult<Price> {
        if !["1K", "2K", "4K"].contains(&resolution) {
            return Err("invalid_settings".into());
        }
        let catalog = self.request(Method::GET, &format!("/v1/models/{MODEL}"), None)?;
        parse_price(&catalog, resolution)
    }

    pub fn submit(
        &self,
        prompt: &str,
        references: &[String],
        ratio: &str,
        resolution: &str,
        client_ref: &str,
        cap: f64,
        price: &Price,
    ) -> AppResult<RemoteTask> {
        let payload = submission_body(
            prompt, references, ratio, resolution, client_ref, cap, price,
        )?;
        let result = self.request(Method::POST, "/v1/media", Some(&payload))?;
        // A successful HTTP response that lacks a usable ID remains uncertain.
        let id = result["id"]
            .as_str()
            .filter(|id| valid_remote_id(id))
            .ok_or("submit_uncertain")?;
        let task = RemoteTask {
            job_id: id.into(),
            gen_id: None,
            status: "queued".into(),
            url: None,
            cost: Some(price.rub),
        };
        // Preserve the known task ID even if an immediate result shape changes.
        // Subsequent GET can recover it without repeating the paid request.
        if result.get("status").is_some() {
            Ok(parse_task(&result, &task).unwrap_or(task))
        } else {
            Ok(task)
        }
    }

    pub fn status(&self, task: &RemoteTask) -> AppResult<RemoteTask> {
        if !valid_remote_id(&task.job_id) {
            return Err("invalid_job_id".into());
        }
        parse_task(
            &self.request(Method::GET, &format!("/v1/media/{}", task.job_id), None)?,
            task,
        )
    }
}

fn retry_delay(attempt: u64) {
    #[cfg(not(test))]
    std::thread::sleep(Duration::from_secs(attempt + 1));
    #[cfg(test)]
    let _ = attempt;
}

fn number(value: &Value) -> Option<f64> {
    value
        .as_f64()
        .or_else(|| value.as_str()?.parse().ok())
        .filter(|n| n.is_finite() && *n >= 0.0)
}

fn parse_balance(value: &Value) -> AppResult<f64> {
    // amount includes reservations. Only available is spendable.
    number(&value["available"]).ok_or_else(|| "balance_unavailable".into())
}

fn parse_price(value: &Value, resolution: &str) -> AppResult<Price> {
    let model = if value["id"] == MODEL {
        value
    } else if value["data"]["id"] == MODEL {
        &value["data"]
    } else {
        value["data"]
            .as_array()
            .and_then(|models| models.iter().find(|model| model["id"] == MODEL))
            .ok_or("model_unavailable")?
    };
    let provider = &model["top_provider"];
    let name = provider["name"]
        .as_str()
        .filter(|name| !name.is_empty() && name.len() <= 80)
        .ok_or("unknown_price")?;
    let pricing = &provider["pricing"];
    if pricing["currency"] != "RUB" {
        return Err("unknown_price".into());
    }
    // Fixed RUB tiers only: never present token pricing as a fixed quote.
    let tiers = pricing["tiers"].as_array().ok_or("unknown_price")?;
    let condition = format!("image_resolution={resolution}");
    let tier = tiers
        .iter()
        .find(|tier| tier["conditions"] == json!([condition]))
        .or_else(|| tiers.iter().find(|tier| tier["conditions"] == json!([])))
        .ok_or("unknown_price")?;
    Ok(Price {
        rub: number(&tier["cost_rub"]).ok_or("unknown_price")?,
        provider: name.into(),
    })
}

fn submission_body(
    prompt: &str,
    references: &[String],
    ratio: &str,
    resolution: &str,
    client_ref: &str,
    cap: f64,
    price: &Price,
) -> AppResult<Value> {
    if !cap.is_finite() || cap < 0.0 || !price.rub.is_finite() || price.rub < 0.0 {
        return Err("unknown_price".into());
    }
    if price.rub > cap + 0.000001 {
        return Err("price_changed".into());
    }
    if prompt.trim().is_empty()
        || prompt.chars().count() > 20_000
        || references.len() > 10
        || !["1K", "2K", "4K"].contains(&resolution)
        || !["1:1", "3:4", "4:3", "9:16", "16:9"].contains(&ratio)
    {
        return Err("invalid_settings".into());
    }
    for reference in references {
        let (header, bytes) = reference.split_once(',').ok_or("image_invalid")?;
        if ![
            "data:image/png;base64",
            "data:image/jpeg;base64",
            "data:image/webp;base64",
        ]
        .contains(&header)
            || bytes.is_empty()
            || bytes.len() > imaging::MAX_REFERENCE_IMAGE_BYTES * 4 / 3 + 8
        {
            return Err("image_invalid".into());
        }
    }
    let images: Vec<_> = references
        .iter()
        .map(|image| json!({"type":"base64", "data":image}))
        .collect();
    Ok(json!({
        "model": MODEL,
        "input": {"prompt":prompt,"images":images,"aspect_ratio":ratio,"image_resolution":resolution,"output_format":"png"},
        "provider": {"only":[price.provider],"allow_fallbacks":false,"require_parameters":true,"max_price":{"image":cap,"request":cap}},
        "async":true,
        "user":client_ref
    }))
}

fn provider_error(code: Option<&str>, status: u16) -> String {
    match code {
        Some("CONTENT_POLICY_VIOLATION" | "CONTENT_REFUSED" | "SAFETY_VIOLATION") => {
            "content_refused"
        }
        Some("INSUFFICIENT_FUNDS" | "INSUFFICIENT_BALANCE") => "insufficient_credits",
        _ => match status {
            401 => "auth",
            402 => "insufficient_credits",
            403 => "scope",
            404 => "job_not_found",
            413 => "upload_too_large",
            429 => "rate_limit",
            400 | 422 => "invalid_settings",
            _ => "provider_error",
        },
    }
    .into()
}

pub fn parse_task(data: &Value, old: &RemoteTask) -> AppResult<RemoteTask> {
    if let Some(id) = data["id"].as_str() {
        if id != old.job_id {
            return Err("provider_response".into());
        }
    }
    if data["model"].as_str().is_some_and(|model| model != MODEL) {
        return Err("wrong_model".into());
    }
    let status = match data["status"].as_str().unwrap_or("") {
        "pending" | "queued" => "queued",
        "processing" | "running" => "running",
        "failed" | "cancelled" | "canceled" => "failed",
        "completed" | "succeeded" => "completed",
        _ => return Err("provider_response".into()),
    };
    let mut task = RemoteTask {
        status: status.into(),
        cost: number(&data["usage"]["cost_rub"]).or(old.cost),
        ..old.clone()
    };
    if status == "completed" {
        let result = data.get("data").ok_or("provider_response")?;
        let url = result["url"]
            .as_str()
            .or_else(|| result.as_array()?.first()?["url"].as_str())
            .or_else(|| result["images"].as_array()?.first()?["url"].as_str());
        task.url = Some(if let Some(url) = url {
            media_url(url)?
        } else {
            let encoded = result["b64_json"]
                .as_str()
                .or_else(|| result.as_array()?.first()?["b64_json"].as_str())
                .ok_or("provider_response")?;
            let bytes = inline_bytes(encoded)?;
            // Check decoding and pixel limits before storing an inline result.
            imaging::decode(&bytes)?;
            format!("data:image/png;base64,{}", STANDARD.encode(bytes))
        });
    }
    Ok(task)
}

pub fn media_url(raw: &str) -> AppResult<String> {
    let url = url::Url::parse(raw).map_err(|_| "provider_response")?;
    if !is_public_https(&url) {
        return Err("provider_response".into());
    }
    Ok(url.to_string())
}

fn is_public_https(url: &url::Url) -> bool {
    if url.scheme() != "https"
        || !url.username().is_empty()
        || url.password().is_some()
        || url.port().is_some_and(|port| port != 443)
    {
        return false;
    }
    match url.host() {
        Some(url::Host::Domain(host)) => {
            host.contains('.')
                && host != "localhost"
                && !host.ends_with(".localhost")
                && !host.ends_with(".local")
                && !host.ends_with(".internal")
        }
        Some(url::Host::Ipv4(ip)) => {
            !(ip.is_private()
                || ip.is_loopback()
                || ip.is_link_local()
                || ip.is_unspecified()
                || ip.is_broadcast()
                || ip.is_multicast())
        }
        Some(url::Host::Ipv6(_)) | None => false,
    }
}

pub fn download(raw: &str) -> AppResult<Vec<u8>> {
    if raw.starts_with("data:image/") {
        return imaging::png_bytes(&imaging::decode(&inline_bytes(raw)?)?);
    }
    let url = media_url(raw)?;
    // Separate unauthenticated client: never forward the API credential to a CDN.
    let http = Client::builder()
        .timeout(Duration::from_secs(60))
        .connect_timeout(Duration::from_secs(15))
        .redirect(reqwest::redirect::Policy::custom(|attempt| {
            if attempt.previous().len() >= 5 || !is_public_https(attempt.url()) {
                attempt.stop()
            } else {
                attempt.follow()
            }
        }))
        .build()
        .map_err(|_| "network")?;
    for attempt in 0..3 {
        let response = match http.get(&url).send() {
            Ok(response) if response.status().is_success() => response,
            Ok(response) if !matches!(response.status().as_u16(), 429 | 500 | 502 | 503 | 504) => {
                return Err("download_failed".into());
            }
            _ if attempt < 2 => {
                retry_delay(attempt);
                continue;
            }
            _ => return Err("download_failed".into()),
        };
        if response
            .content_length()
            .is_some_and(|size| size > imaging::MAX_BYTES as u64)
        {
            return Err("image_too_large".into());
        }
        let mut bytes = Vec::new();
        response
            .take((imaging::MAX_BYTES + 1) as u64)
            .read_to_end(&mut bytes)
            .map_err(|_| "download_failed")?;
        return imaging::png_bytes(&imaging::decode(&bytes).map_err(|_| "download_failed")?);
    }
    Err("download_failed".into())
}

fn inline_bytes(raw: &str) -> AppResult<Vec<u8>> {
    let encoded = if raw.starts_with("data:") {
        let (header, encoded) = raw.split_once(',').ok_or("image_invalid")?;
        if ![
            "data:image/png;base64",
            "data:image/jpeg;base64",
            "data:image/webp;base64",
        ]
        .contains(&header)
        {
            return Err("image_invalid".into());
        }
        encoded
    } else {
        raw
    };
    if encoded.len() > imaging::MAX_BYTES * 4 / 3 + 8 {
        return Err("image_too_large".into());
    }
    let bytes = STANDARD.decode(encoded).map_err(|_| "image_invalid")?;
    if bytes.is_empty() || bytes.len() > imaging::MAX_BYTES {
        return Err("image_too_large".into());
    }
    Ok(bytes)
}

#[cfg(test)]
#[path = "protocol_tests.rs"]
mod tests;
