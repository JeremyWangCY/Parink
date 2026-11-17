use std::io::Read;

use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use flate2::read::ZlibDecoder;
use serde_json::Value;

use crate::{CoreError, Result};

pub fn decode_card_bytes(bytes: &[u8]) -> Result<Value> {
    if bytes.starts_with(b"\x89PNG\r\n\x1a\n") {
        decode_png(bytes)
    } else {
        parse_json(bytes)
    }
}

fn parse_json(bytes: &[u8]) -> Result<Value> {
    let text = std::str::from_utf8(bytes)
        .map_err(|_| CoreError::Invalid("角色卡不是有效 UTF-8 JSON 或 PNG".into()))?;
    Ok(serde_json::from_str(text.trim_start_matches('\u{feff}'))?)
}

fn decode_png(bytes: &[u8]) -> Result<Value> {
    let mut offset = 8;
    while offset + 12 <= bytes.len() {
        let length = u32::from_be_bytes(bytes[offset..offset + 4].try_into().unwrap()) as usize;
        let kind = &bytes[offset + 4..offset + 8];
        let start = offset + 8;
        let end = start
            .checked_add(length)
            .ok_or_else(|| CoreError::Invalid("PNG 块长度溢出".into()))?;
        if end + 4 > bytes.len() {
            return Err(CoreError::Invalid("PNG 文件不完整".into()));
        }
        let data = &bytes[start..end];
        for (keyword, value) in text_chunks(kind, data)? {
            if matches!(keyword.as_str(), "chara" | "ccv3") {
                let decoded = BASE64
                    .decode(value.trim())
                    .map_err(|_| CoreError::Invalid("PNG 角色数据不是有效 Base64".into()))?;
                return parse_json(&decoded);
            }
        }
        offset = end + 4;
        if kind == b"IEND" {
            break;
        }
    }
    Err(CoreError::Invalid(
        "PNG 中没有 chara / ccv3 角色卡数据".into(),
    ))
}

fn text_chunks(kind: &[u8], data: &[u8]) -> Result<Vec<(String, String)>> {
    match kind {
        b"tEXt" => {
            let split = data
                .iter()
                .position(|byte| *byte == 0)
                .ok_or_else(|| CoreError::Invalid("PNG tEXt 缺少分隔符".into()))?;
            Ok(vec![(latin1(&data[..split]), latin1(&data[split + 1..]))])
        }
        b"zTXt" => {
            let split = data
                .iter()
                .position(|byte| *byte == 0)
                .ok_or_else(|| CoreError::Invalid("PNG zTXt 缺少分隔符".into()))?;
            if data.get(split + 1) != Some(&0) {
                return Err(CoreError::Invalid("不支持的 PNG zTXt 压缩方式".into()));
            }
            Ok(vec![(latin1(&data[..split]), inflate(&data[split + 2..])?)])
        }
        b"iTXt" => {
            let split = data
                .iter()
                .position(|byte| *byte == 0)
                .ok_or_else(|| CoreError::Invalid("PNG iTXt 缺少分隔符".into()))?;
            let compressed = data.get(split + 1) == Some(&1);
            if split + 2 >= data.len() {
                return Err(CoreError::Invalid("PNG iTXt 压缩字段不完整".into()));
            }
            let mut cursor = split + 3;
            for _ in 0..2 {
                if cursor >= data.len() {
                    return Err(CoreError::Invalid("PNG iTXt 语言字段不完整".into()));
                }
                let end = data[cursor..]
                    .iter()
                    .position(|byte| *byte == 0)
                    .ok_or_else(|| CoreError::Invalid("PNG iTXt 语言字段不完整".into()))?;
                cursor += end + 1;
            }
            if cursor > data.len() {
                return Err(CoreError::Invalid("PNG iTXt 正文不完整".into()));
            }
            let text = if compressed {
                inflate(&data[cursor..])?
            } else {
                std::str::from_utf8(&data[cursor..])
                    .map_err(|_| CoreError::Invalid("PNG iTXt 不是有效 UTF-8".into()))?
                    .to_owned()
            };
            Ok(vec![(latin1(&data[..split]), text)])
        }
        _ => Ok(Vec::new()),
    }
}

fn inflate(bytes: &[u8]) -> Result<String> {
    let mut decoder = ZlibDecoder::new(bytes);
    let mut output = Vec::new();
    decoder.read_to_end(&mut output)?;
    Ok(String::from_utf8_lossy(&output).into_owned())
}

fn latin1(bytes: &[u8]) -> String {
    bytes.iter().map(|byte| char::from(*byte)).collect()
}

#[cfg(test)]
mod tests {
    use super::decode_card_bytes;
    use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
    use serde_json::json;

    #[test]
    fn reads_plain_json_and_png_text_card() {
        assert_eq!(
            decode_card_bytes(br#"{"name":"JSON"}"#).unwrap()["name"],
            "JSON"
        );
        let encoded = BASE64.encode(serde_json::to_vec(&json!({"name":"PNG"})).unwrap());
        let mut data = b"chara\0".to_vec();
        data.extend_from_slice(encoded.as_bytes());
        let mut png = b"\x89PNG\r\n\x1a\n".to_vec();
        png.extend_from_slice(&(data.len() as u32).to_be_bytes());
        png.extend_from_slice(b"tEXt");
        png.extend_from_slice(&data);
        png.extend_from_slice(&[0; 4]);
        png.extend_from_slice(&[0, 0, 0, 0]);
        png.extend_from_slice(b"IEND");
        png.extend_from_slice(&[0; 4]);
        assert_eq!(decode_card_bytes(&png).unwrap()["name"], "PNG");
    }
}
