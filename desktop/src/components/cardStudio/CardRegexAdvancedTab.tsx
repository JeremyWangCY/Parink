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
        <p className="muted">
          对应 SillyTavern 的 <code>extensions.regex_scripts</code> 结构，保存在原始角色卡 JSON 中；发送规则作用于提示词，显示规则作用于楼层渲染。
        </p>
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
        <p className="muted">
          用于 depth_prompt、MVU 初始化、正则脚本、图片提示词等扩展字段。只修改 <code>data.extensions</code>，不会损坏 V1/V2/V3 根结构。
        </p>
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
