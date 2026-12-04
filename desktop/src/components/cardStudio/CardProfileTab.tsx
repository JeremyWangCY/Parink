import { Save } from '../icons';

export function CardProfileTab({
  fields,
  onChangeFields,
  onSave,
}: {
  fields: Record<string, string>;
  onChangeFields: (next: Record<string, string>) => void;
  onSave: () => void;
}) {
  return (
    <div className="card-studio-scroll two-column">
      <div className="settings-form">
        <h3>卡片字段</h3>
        <div className="form-grid two">
          <label>
            名字
            <input
              value={fields.name ?? ''}
              onChange={(event) => onChangeFields({ ...fields, name: event.target.value })}
            />
          </label>
          <label>
            作者
            <input
              value={fields.creator ?? ''}
              onChange={(event) => onChangeFields({ ...fields, creator: event.target.value })}
            />
          </label>
        </div>
        <label>
          描述 / 设定
          <textarea
            rows={12}
            value={fields.description ?? ''}
            onChange={(event) => onChangeFields({ ...fields, description: event.target.value })}
          />
        </label>
        <div className="form-grid two">
          <label>
            性格
            <textarea
              rows={5}
              value={fields.personality ?? ''}
              onChange={(event) => onChangeFields({ ...fields, personality: event.target.value })}
            />
          </label>
          <label>
            场景
            <textarea
              rows={5}
              value={fields.scenario ?? ''}
              onChange={(event) => onChangeFields({ ...fields, scenario: event.target.value })}
            />
          </label>
        </div>
        <button className="primary card-studio-save" onClick={onSave}>
          <Save size={15} />
          保存档案
        </button>
      </div>
      <div className="settings-form">
        <h3>提示词</h3>
        <label>
          主开场白
          <textarea
            rows={7}
            value={fields.firstMes ?? ''}
            onChange={(event) => onChangeFields({ ...fields, firstMes: event.target.value })}
          />
        </label>
        <label>
          文风示例
          <textarea
            rows={7}
            value={fields.mesExample ?? ''}
            onChange={(event) => onChangeFields({ ...fields, mesExample: event.target.value })}
          />
        </label>
        <label>
          系统提示词 / main
          <textarea
            rows={5}
            value={fields.systemPrompt ?? ''}
            onChange={(event) => onChangeFields({ ...fields, systemPrompt: event.target.value })}
          />
        </label>
        <label>
          历史后指令 / jailbreak
          <textarea
            rows={5}
            value={fields.postHistoryInstructions ?? ''}
            onChange={(event) => onChangeFields({ ...fields, postHistoryInstructions: event.target.value })}
          />
        </label>
      </div>
    </div>
  );
}
