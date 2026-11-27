import fs from 'node:fs';
import path from 'node:path';

/**
 * 在 `tauri android init` 之后修补生成的 Android MainActivity：
 * 开启 `handleBackNavigation = true`，让系统返回手势/按键先走 WebView 历史栈（配合前端 backStack 逐层回退），
 * 仅在首页根栈清空时才退出应用。
 */
const mainActivityPath = path.resolve(
  'src-tauri/gen/android/app/src/main/java/dev/gorp/desktop/MainActivity.kt',
);

if (!fs.existsSync(mainActivityPath)) {
  console.error(`[patch-android-activity] Not found: ${mainActivityPath}`);
  process.exit(1);
}

let content = fs.readFileSync(mainActivityPath, 'utf8');
if (!content.includes('override val handleBackNavigation')) {
  content = content.replace(
    'class MainActivity : TauriActivity() {',
    'class MainActivity : TauriActivity() {\n  override val handleBackNavigation: Boolean = true\n',
  );
  fs.writeFileSync(mainActivityPath, content, 'utf8');
  console.log('[patch-android-activity] Enabled handleBackNavigation = true in MainActivity.kt');
} else {
  console.log('[patch-android-activity] handleBackNavigation already set in MainActivity.kt');
}
