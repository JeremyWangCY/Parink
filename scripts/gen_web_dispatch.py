#!/usr/bin/env python3
"""生成 web 桥的命令分发表（`desktop/src-tauri/src/webserve_dispatch.rs`）。

背景：桌面端有 188 个 `#[tauri::command]`，浏览器里没有 Tauri 内核，前端只能走 mock。
本工具把 `lib.rs` 的 `generate_handler!` 清单翻译成 `dispatch(app, cmd, args)`：
参数用 `arg()` 取出来**不写类型**，交给 Rust 的类型推断对上命令签名，
因此不需要跨模块写全路径类型名，也不怕以后加参数。

用法：
    python scripts/gen_web_dispatch.py            # 重新生成
    python scripts/gen_web_dispatch.py --check    # 只校验生成结果是否最新（CI 用）

新增命令后请重跑本脚本，否则 web 端会返回「该命令未接入 web 桥」。
"""

from __future__ import annotations

import argparse
import os
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
LIB_RS = os.path.join(ROOT, "desktop", "src-tauri", "src", "lib.rs")
OUT_RS = os.path.join(ROOT, "desktop", "src-tauri", "src", "webserve_dispatch.rs")

SPECIAL_STATE = ("State<'",)
SPECIAL_APP = ("AppHandle",)

# 仅限隐藏沙箱窗口 / 移动端插件沙箱与宿主通信的内部桥命令，严禁通过 HTTP web 桥暴露。
EXCLUDED_COMMANDS = frozenset(
    {
        "sandbox_ready",
        "sandbox_debug",
        "template_result",
        "plugin_result",
        "plugin_requests",
    }
)


def is_excluded_command(path: str) -> bool:
    name = path.split("::")[-1]
    return (
        path.startswith("sandbox::")
        or name in EXCLUDED_COMMANDS
        or name.startswith("sandbox_bridge_")
    )


def handler_items() -> list[str]:
    text = open(LIB_RS, encoding="utf-8").read()
    body = re.search(r"generate_handler!\[(.*?)\n\s*\]", text, re.S)
    if not body:
        raise SystemExit("找不到 generate_handler! 清单")
    items = []
    for raw in body.group(1).split("\n"):
        item = raw.strip().rstrip(",")
        if "::" in item and not is_excluded_command(item):
            items.append(item)
    return items


def file_for(path: str) -> str:
    parts = path.split("::")
    if parts[0] == "crate":
        parts = parts[1:]
    src = os.path.join(ROOT, "desktop", "src-tauri", "src")
    if len(parts) >= 3:
        nested = os.path.join(src, parts[0], parts[1] + ".rs")
        if os.path.exists(nested):
            return nested
    return os.path.join(src, parts[0] + ".rs")


def split_params(text: str) -> list[str]:
    out, depth, buf = [], 0, []
    for ch in text:
        if ch in "<([{":
            depth += 1
        elif ch in ">)]}":
            depth -= 1
        if ch == "," and depth == 0:
            out.append("".join(buf).strip())
            buf = []
        else:
            buf.append(ch)
    if "".join(buf).strip():
        out.append("".join(buf).strip())
    return out


def signature(path: str) -> tuple[bool, list[tuple[str, str]], str]:
    """返回 (是否 async, [(参数名, 类型)], 返回类型文本)。"""
    name = path.split("::")[-1]
    source = file_for(path)
    if not os.path.exists(source):
        raise SystemExit(f"{path}: 找不到源文件 {source}")
    text = open(source, encoding="utf-8").read()
    match = re.search(r"pub (async )?fn " + re.escape(name) + r"\s*\(", text)
    if not match:
        raise SystemExit(f"{path}: {source} 里找不到函数定义")
    start = match.end() - 1
    depth, index = 0, start
    while index < len(text):
        if text[index] == "(":
            depth += 1
        elif text[index] == ")":
            depth -= 1
            if depth == 0:
                break
        index += 1
    params = []
    for raw in split_params(text[start + 1 : index]):
        if not raw:
            continue
        if ":" not in raw:
            raise SystemExit(f"{path}: 无法解析参数 {raw!r}")
        name_part, type_part = raw.split(":", 1)
        # `mut profile: T` 这类参数的 `mut` 属于函数内部绑定，分发表按值传即可。
        name_part = name_part.strip()
        if name_part.startswith("mut "):
            name_part = name_part[4:].strip()
        params.append((name_part, type_part.strip()))
    rest = text[index + 1 :]
    ret_match = re.match(r"\s*->\s*([^{]+)", rest)
    return_type = ret_match.group(1).strip() if ret_match else ""
    return bool(match.group(1)), params, return_type


def camel(name: str) -> str:
    head, *rest = name.split("_")
    return head + "".join(word[:1].upper() + word[1:] for word in rest)


def render() -> str:
    items = handler_items()
    seen: dict[str, str] = {}
    lines = [
        "//! 由 `scripts/gen_web_dispatch.py` 生成，**不要手改**。",
        "//!",
        "//! 逐条对应 `lib.rs` 的 `generate_handler!` 清单；新增命令后重跑生成脚本。",
        "",
        "use serde_json::Value;",
        "use tauri::Manager;",
        "",
        "/// 按 tauri 的口径取参数：先 camelCase，再 snake_case；缺省给 null（Option 参数即 None）。",
        "fn arg<T: serde::de::DeserializeOwned>(",
        "    args: &Value,",
        "    camel_case: &str,",
        "    snake_case: &str,",
        ") -> Result<T, String> {",
        "    let value = args",
        "        .get(camel_case)",
        "        .or_else(|| args.get(snake_case))",
        "        .cloned()",
        "        .unwrap_or(Value::Null);",
        "    serde_json::from_value(value)",
        "        .map_err(|error| format!(\"参数 {camel_case} 解析失败：{error}\"))",
        "}",
        "",
        "fn to_value<T: serde::Serialize>(value: T) -> Result<Value, String> {",
        "    serde_json::to_value(value).map_err(|error| error.to_string())",
        "}",
        "",
        "/// 调用一条桌面命令；未接入的命令返回可读错误，前端据此提示。",
        "pub async fn dispatch(",
        "    app: &tauri::AppHandle,",
        "    cmd: &str,",
        "    args: &Value,",
        ") -> Result<Value, String> {",
        "    match cmd {",
    ]
    for path in items:
        name = path.split("::")[-1]
        if name in seen:
            raise SystemExit(f"命令名重复：{name}（{seen[name]} 与 {path}）")
        seen[name] = path
        is_async, params, return_type = signature(path)
        fallible = return_type.startswith("Result<") or return_type.startswith(
            "std::result::Result<"
        )
        # 返回 () 的命令不要 `let out = ...`（clippy 的 let_unit_value 会挡门禁）。
        unit_return = return_type in ("", "()") or bool(
            re.match(r"^(?:std::result::)?Result<\s*\(\s*\)\s*,", return_type)
        )
        rust_path = "crate::" + path
        call_args = []
        body = ["        " + f'"{name}" => {{']
        needs_state = any(typ.startswith(SPECIAL_STATE) for _, typ in params)
        if needs_state:
            body.append("            let state = app.state::<crate::AppState>();")
        for pname, ptype in params:
            if ptype.startswith(SPECIAL_STATE):
                call_args.append("state")
            elif ptype in ("AppHandle", "tauri::AppHandle"):
                call_args.append("app.clone()")
            elif ptype == "&AppHandle":
                call_args.append("app")
            elif "AppHandle" in ptype:
                raise SystemExit(f"{path}: 暂不支持参数类型 {ptype}")
            elif ptype.startswith("&"):
                # 引用参数：反序列化成拥有所有权的值，再按引用传进去（切片用 Vec 承接）。
                owned = ptype[1:].strip()
                owned = owned.removeprefix("mut ").strip()
                local = "p_" + pname
                if owned.startswith("["):
                    value_type = "Vec<" + owned[1:-1].strip() + ">"
                    body.append(
                        '            let {}: {} = arg(args, "{}", "{}")?;'.format(
                            local, value_type, camel(pname), pname
                        )
                    )
                else:
                    body.append(
                        '            let {} = arg(args, "{}", "{}")?;'.format(
                            local, camel(pname), pname
                        )
                    )
                call_args.append("&" + local)
            else:
                local = "p_" + pname
                body.append(
                    "            let {} = arg(args, \"{}\", \"{}\")?;".format(
                        local, camel(pname), pname
                    )
                )
                call_args.append(local)
        call = "{}({})".format(rust_path, ", ".join(call_args))
        if unit_return:
            if is_async and fallible:
                body.append(
                    "            {}.await.map_err(|error| error.to_string())?;".format(call)
                )
            elif is_async:
                body.append("            {}.await;".format(call))
            elif fallible:
                body.append("            {}.map_err(|error| error.to_string())?;".format(call))
            else:
                body.append("            {};".format(call))
            body.append("            to_value(())")
        elif is_async and fallible:
            body.append(
                "            let out = {}.await.map_err(|error| error.to_string())?;".format(
                    call
                )
            )
        elif is_async:
            body.append("            let out = {}.await;".format(call))
        elif fallible:
            body.append(
                "            let out = {}.map_err(|error| error.to_string())?;".format(call)
            )
        else:
            body.append("            let out = {};".format(call))
        if not unit_return:
            body.append("            to_value(out)")
        body.append("        }")
        lines.extend(body)
    lines += [
        '        other => Err(format!("该命令尚未接入 web 桥：{other}")),',
        "    }",
        "}",
        "",
    ]
    return "\n".join(lines)


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--check", action="store_true", help="只校验生成结果是否最新")
    options = parser.parse_args()
    rendered = format_source(render())
    if options.check:
        current = open(OUT_RS, encoding="utf-8").read() if os.path.exists(OUT_RS) else ""
        # 两遍都过 rustfmt：生成器自己写出的文本与 `cargo fmt` 之后的文件才对得上，
        # 否则每次 `--check` 都会误报过期（守关实测踩过）。
        if format_source(current) != rendered:
            print("webserve_dispatch.rs 已过期，请运行 python scripts/gen_web_dispatch.py")
            return 1
        print("webserve_dispatch.rs 是最新的")
        return 0
    with open(OUT_RS, "w", encoding="utf-8", newline="\n") as handle:
        handle.write(rendered)
    print(f"已生成 {os.path.relpath(OUT_RS, ROOT)}（{rendered.count('=> {')} 条命令）")
    return 0


def format_source(text: str) -> str:
    """用 rustfmt 规范化源码；找不到 rustfmt 或格式化失败时原样返回。"""
    rustfmt = shutil.which("rustfmt")
    if not rustfmt or not text.strip():
        return text
    # 走 stdin：给文件参数时 rustfmt 会在输出开头加一行 `路径:` 头，直接写回文件会污染源码。
    result = subprocess.run(
        [rustfmt, "--edition", "2021"],
        input=text,
        capture_output=True,
        text=True,
        encoding="utf-8",
    )
    if result.returncode == 0 and result.stdout:
        return result.stdout
    return text


if __name__ == "__main__":
    sys.exit(main())
