use serde::Deserialize;
use serde_json::value::RawValue;

use crate::CoreError;

fn invalid() -> CoreError {
    CoreError::Invalid("Invalid social response")
}

type Raw<'a> = Option<&'a RawValue>;

fn text(value: Raw<'_>) -> bool {
    value
        .filter(|v| v.get().trim_start().starts_with('"'))
        .and_then(|v| serde_json::from_str::<&str>(v.get()).ok())
        .is_some_and(|s| !s.is_empty())
}

fn num(value: Raw<'_>) -> bool {
    value.is_some_and(|v| serde_json::from_str::<i64>(v.get()).is_ok())
}

#[derive(Deserialize)]
struct SocialResponse<'a> {
    #[serde(borrow, default)]
    result: Option<Box<SocialResponse<'a>>>,
    #[serde(borrow, default)]
    status: Raw<'a>,
    #[serde(borrow, default)]
    data: Raw<'a>,
}

#[derive(Deserialize)]
struct SocialData<'a> {
    #[serde(borrow, default)]
    data: Raw<'a>,
    #[serde(borrow, default)]
    groups: Option<Vec<GroupRow<'a>>>,
    #[serde(borrow, default)]
    messages: Option<Vec<MessageRow<'a>>>,
    #[serde(borrow, default)]
    posts: Option<Vec<PostRow<'a>>>,
}

#[derive(Deserialize)]
struct GroupRow<'a> {
    #[serde(borrow, default)]
    id: Raw<'a>,
    #[serde(borrow, default)]
    last_updated_at: Raw<'a>,
    #[serde(borrow, default)]
    users: Option<Vec<GroupUser<'a>>>,
}

#[derive(Deserialize)]
struct GroupUser<'a> {
    #[serde(borrow, default)]
    user_id: Raw<'a>,
    #[serde(borrow, default)]
    joined_at: Raw<'a>,
}

#[derive(Deserialize)]
struct MessageRow<'a> {
    #[serde(borrow, default)]
    id: Raw<'a>,
    #[serde(borrow, default)]
    user_id: Raw<'a>,
    #[serde(borrow, default)]
    created_at: Raw<'a>,
}

#[derive(Deserialize)]
struct PostRow<'a> {
    #[serde(borrow, default)]
    uid: Raw<'a>,
    #[serde(borrow, default)]
    user: Raw<'a>,
    #[serde(borrow, default)]
    items: Option<Vec<PostItem<'a>>>,
}

#[derive(Deserialize)]
struct PostItem<'a> {
    #[serde(borrow, default)]
    uid: Raw<'a>,
}

/// Validates the response shape and returns the inner data object verbatim.
/// Typed borrowed parsing replaces the old DOM parse + re-serialize, which
/// Kotlin then parsed again with Gson.
pub(crate) fn parse(bytes: &[u8], kind: i32) -> Result<Vec<u8>, CoreError> {
    if bytes.len() > 16 * 1024 * 1024 {
        return Err(CoreError::Limit("Social response too large"));
    }
    let root: SocialResponse<'_> = serde_json::from_slice(bytes).map_err(|_| invalid())?;
    let response = root.result.as_deref().unwrap_or(&root);
    let status = response
        .status
        .and_then(|v| serde_json::from_str::<i64>(v.get()).ok())
        .ok_or_else(invalid)?;
    if status != 200 {
        return Err(CoreError::Server {
            status,
            message: "Social request rejected".into(),
        });
    }
    let outer = response.data.ok_or_else(invalid)?;
    // data may wrap the payload one level deeper: {data: {data: {...}}}.
    let inner = serde_json::from_str::<SocialData<'_>>(outer.get())
        .ok()
        .and_then(|parsed| parsed.data)
        .unwrap_or(outer);
    let parsed: SocialData<'_> = serde_json::from_str(inner.get()).map_err(|_| invalid())?;
    let (count, valid) = match kind {
        1 => {
            let rows = parsed.groups.ok_or_else(invalid)?;
            let valid = rows.iter().all(|row| {
                text(row.id)
                    && num(row.last_updated_at)
                    && row.users.as_ref().is_some_and(|users| {
                        users
                            .iter()
                            .all(|user| text(user.user_id) && num(user.joined_at))
                    })
            });
            (rows.len(), valid)
        }
        2 => {
            let rows = parsed.messages.ok_or_else(invalid)?;
            let valid = rows
                .iter()
                .all(|row| text(row.id) && text(row.user_id) && num(row.created_at));
            (rows.len(), valid)
        }
        3 => {
            let rows = parsed.posts.ok_or_else(invalid)?;
            let valid = rows.iter().all(|row| {
                text(row.uid)
                    && text(row.user)
                    && row
                        .items
                        .as_ref()
                        .is_some_and(|items| items.iter().all(|item| text(item.uid)))
            });
            (rows.len(), valid)
        }
        _ => return Err(invalid()),
    };
    if count > 2048 {
        return Err(CoreError::Limit("Too many social records"));
    }
    if !valid {
        return Err(invalid());
    }
    Ok(inner.get().as_bytes().to_vec())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rollcall_posts_validate_and_return_inner_data() {
        let body = br#"{"result":{"status":200,"data":{"data":{"posts":[
            {"uid":"p1","user":"u1","items":[{"uid":"i1"}]}
        ]}}}}"#;
        let out = parse(body, 3).unwrap();
        assert!(String::from_utf8(out).unwrap().contains("\"posts\""));
        let bad =
            br#"{"result":{"status":200,"data":{"posts":[{"uid":"","user":"u1","items":[]}]}}}"#;
        assert!(parse(bad, 3).is_err());
        let rejected = br#"{"result":{"status":403,"data":{}}}"#;
        assert!(parse(rejected, 3).is_err());
    }
}
