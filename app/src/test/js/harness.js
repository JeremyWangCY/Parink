// 在 Node 的 vm 上下文里模拟 JavaScriptSandbox 隔离环境：没有 module/require，只有全局对象。
// 用法：node harness.js <assets/template 目录>  （输入 JSON 走 stdin，输出 JSON 走 stdout）
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const dir = process.argv[2];
const context = vm.createContext({});
for (const file of ['lodash.min.js', 'ejs.js', 'runtime.js']) {
    vm.runInContext(fs.readFileSync(path.join(dir, file), 'utf8'), context, { filename: file });
}
const input = fs.readFileSync(0, 'utf8');
context.__input = input;
vm.runInContext('GoRPTemplate.run(__input)', context).then(
    (out) => process.stdout.write(out),
    (err) => { process.stderr.write(String(err && err.stack || err)); process.exit(1); },
);
