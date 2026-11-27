import { useEffect, useState } from 'react';
import { getVersion } from '@tauri-apps/api/app';
import { Download, RefreshCw } from '../icons';
import { api } from '../../lib/api';
import { APP_VERSION, checkGithubUpdate, RELEASES_PAGE_URL, type UpdateCheckResult } from '../../lib/version';
import { Switch } from '../Switch';

export function AboutPanel({
  settings,
  saveSetting,
  notify,
}: {
  settings: Record<string, string>;
  saveSetting: (key: string, value: string | null) => Promise<void>;
  notify: (message: string) => void;
}) {
  // 兜底值来自 tauri.conf.json（构建时注入），Tauri 窗口里再被 getVersion() 覆盖成安装包实际版本。
  const [version, setVersion] = useState(APP_VERSION);
  const [updateInfo, setUpdateInfo] = useState<UpdateCheckResult | null>(null);
  const [checking, setChecking] = useState(false);
  const [message, setMessage] = useState('');
  const autoCheck = settings.auto_check_update !== 'false';
  useEffect(() => { void getVersion().then(setVersion).catch(() => {}); }, []);
  const checkUpdate = async () => {
    setChecking(true);
    setMessage('');
    try {
      const result = await checkGithubUpdate(version);
      setUpdateInfo(result);
      setMessage(
        result.hasUpdate
          ? `发现新版本 v${result.latestVersion}${result.assetName ? `（${result.assetName}）` : ''}`
          : `已是最新版本（v${version}）。`,
      );
    } catch (reason) {
      setMessage(`检查更新失败：${String(reason)}`);
    } finally {
      setChecking(false);
    }
  };
  return (
    <section className="settings-section about-section">
      <div className="settings-form">
        <div className="about-hero"><h2>Parink</h2><p className="about-version mono">v{version}{updateInfo?.latestVersion && updateInfo.hasUpdate ? ` → v${updateInfo.latestVersion}` : ''}</p></div>
        <div className="diagnostic-card">
          <h4>更新检查</h4>
          <div className="backup-actions">
            <button onClick={() => void checkUpdate()} disabled={checking}>{checking ? <RefreshCw size={14} className="spin" /> : <RefreshCw size={14} />}{checking ? '检查中…' : '检查更新'}</button>
            {updateInfo?.hasUpdate && updateInfo.downloadUrl && (
              <button className="primary" onClick={() => void window.open(updateInfo.downloadUrl!, '_blank')}><Download size={14} />下载安装包</button>
            )}
            <button onClick={() => void window.open(updateInfo?.releaseUrl || RELEASES_PAGE_URL, '_blank')}>打开发布页</button>
          </div>
          <label className="switch-row" style={{ marginTop: 10 }}>
            <span>启动时自动检查更新</span>
            <Switch checked={autoCheck} onChange={(v) => void saveSetting('auto_check_update', v ? 'true' : 'false')} label="启动时自动检查更新" />
          </label>
          {message && <p className="key-import-note">{message}</p>}
          {updateInfo?.hasUpdate && updateInfo.notes && (
            <pre className="logs-pre mono" style={{ marginTop: 6, maxHeight: 140 }}>{updateInfo.notes}</pre>
          )}
        </div>
        <div className="diagnostic-card">
          <h4>运行信息</h4>
          <p>核心：Rust / SQLite WAL</p>
          <div className="backup-actions">
            <button className="secondary" onClick={() => void api.dataDirectory().then((path) => notify(`数据目录：${path}`)).catch((reason) => notify(String(reason)))}>
              <RefreshCw size={14} />查看数据目录
            </button>
          </div>
        </div>
      </div>
    </section>
  );
}
