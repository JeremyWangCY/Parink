import { Save } from '../icons';

export function CardRegexTab({
  regexJson,
  onChange,
  onSave,
}: {
  regexJson: string;
  onChange: (value: string) => void;
  onSave: () => void;
}) {
  return (
    <div className="card-studio-scroll">
      <div className="settings-form">
        <h3>卡内正则脚本</h3>
        <label>
          regex_scripts JSON
          <textarea
            className="code-input"
            rows={22}
            value={regexJson}
            onChange={(event) => onChange(event.target.value)}
            spellCheck={false}
          />
        </label>
        <button className="primary" onClick={onSave}>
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
  return (
    <div className="card-studio-scroll">
      <div className="settings-form">
        <h3>extensions</h3>
        <label>
          扩展 JSON
          <textarea
            className="code-input"
            rows={24}
            value={advanced}
            onChange={(event) => onChange(event.target.value)}
            spellCheck={false}
          />
        </label>
        <button className="primary" onClick={onSave}>
          <Save size={15} />
          保存扩展
        </button>
      </div>
    </div>
  );
}
