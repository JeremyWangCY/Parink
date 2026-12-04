import { Save } from '../icons';
import { useMemo } from 'react';

export function CardRegexTab({
  regexJson,
  onChange,
  onSave,
}: {
  regexJson: string;
  onChange: (value: string) => void;
  onSave: () => void;
}) {
  const valid = useMemo(() => { try { JSON.parse(regexJson); return true; } catch { return false; } }, [regexJson]);
  return (
    <div className="card-studio-scroll">
      <div className="settings-form">
        <h3>正则脚本</h3>
        <label>
          正则脚本 JSON
          <textarea
            className="code-input"
            rows={22}
            value={regexJson}
            onChange={(event) => onChange(event.target.value)}
            spellCheck={false}
          />
        </label>
        {!valid && <p className="error-banner">JSON 格式无效</p>}
        <button className="primary" disabled={!valid} onClick={onSave}>
          <Save size={15} />
          保存正则脚本
        </button>
      </div>
    </div>
  );
}

export function CardAdvancedTab({
  advanced,
  onChange,
  onSave,
}: {
  advanced: string;
  onChange: (value: string) => void;
  onSave: () => void;
}) {
  const valid = useMemo(() => { try { JSON.parse(advanced); return true; } catch { return false; } }, [advanced]);
  return (
    <div className="card-studio-scroll">
      <div className="settings-form">
        <h3>扩展</h3>
        <label>
          扩展 JSON
          <textarea
            className="code-input"
            rows={10}
            value={advanced}
            onChange={(event) => onChange(event.target.value)}
            spellCheck={false}
          />
        </label>
        {!valid && <p className="error-banner">JSON 格式无效</p>}
        <button className="primary" disabled={!valid} onClick={onSave}>
          <Save size={15} />
          保存扩展
        </button>
      </div>
    </div>
  );
}
