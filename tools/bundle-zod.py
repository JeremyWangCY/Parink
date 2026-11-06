"""把 zod 的 npm 包（CommonJS 构建）拼成一个普通脚本 app/src/main/assets/frame/zod.js，页面跑完后 window.z 就是 zod。

只做拼接，不改 zod 的任何一行：从 index.cjs 出发沿 require("./...") 收集文件，每个文件原样包进
function (module, exports, require) {...}，再配一个几行的 require。不执行下载来的代码，也不依赖打包工具。

用法（先自己下载并校验 tarball，再解包到一个空目录）：
    python -I tools/bundle-zod.py <解包后的 package 目录> <tarball 路径> <tarball 来源 URL> <输出路径>
"""
import hashlib
import json
import os
import posixpath
import re
import sys

REQUIRE = re.compile(r'require\("(\.{1,2}/[^"]+)"\)')


def main(package, tarball, url, out):
    with open(os.path.join(package, 'package.json'), encoding='utf-8') as f:
        meta = json.load(f)
    with open(tarball, 'rb') as f:
        raw = f.read()
    sha256 = hashlib.sha256(raw).hexdigest()

    modules = {}
    pending = ['index.cjs']
    while pending:
        name = pending.pop()
        if name in modules:
            continue
        with open(os.path.join(package, *name.split('/')), encoding='utf-8') as f:
            code = f.read()
        modules[name] = code
        base = posixpath.dirname(name)
        for target in REQUIRE.findall(code):
            pending.append(posixpath.normpath(posixpath.join(base, target)))

    lines = [
        '/*! zod %s（MIT，Copyright (c) 2025 Colin McDonnell，许可证见 zod.LICENSE.txt）' % meta['version'],
        ' * 来源 %s' % url,
        ' * tarball sha256 %s' % sha256,
        ' * 由 tools/bundle-zod.py 从包内 CommonJS 构建原样拼接，共 %d 个文件。 */' % len(modules),
        '(function () {',
        '  var defs = {}, cache = {};',
        '  function resolve(from, path) {',
        '    var parts = from.split("/"); parts.pop();',
        '    path.split("/").forEach(function (p) { if (p === "..") parts.pop(); else if (p !== ".") parts.push(p) });',
        '    return parts.join("/");',
        '  }',
        '  function load(name) {',
        '    if (cache[name]) return cache[name].exports;',
        '    if (!defs[name]) throw new Error("zod 包里没有 " + name);',
        '    var module = cache[name] = { exports: {} };',
        '    defs[name].call(module.exports, module, module.exports, function (path) { return load(resolve(name, path)) });',
        '    return module.exports;',
        '  }',
    ]
    for name in sorted(modules):
        lines.append('  defs[%s] = function (module, exports, require) {' % json.dumps(name))
        lines.append(modules[name])
        lines.append('  };')
    lines.append('  window.z = load("index.cjs");')
    lines.append('})();')
    with open(out, 'w', encoding='utf-8', newline='\n') as f:
        f.write('\n'.join(lines) + '\n')
    print('%d 个文件 -> %s' % (len(modules), out))


if __name__ == '__main__':
    main(*sys.argv[1:5])
