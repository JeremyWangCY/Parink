import { useCallback, useEffect, useState } from 'react';
import { Plus } from '../icons';
import { api } from '../../lib/api';
import type { WritingSkill } from '../../types';
import { Select } from '../Select';
import { Switch } from '../Switch';
import { MultiSelect } from '../MultiSelect';
import { stageLabels, stageOrder } from './shared';

export function WritingPanel({
  settings,
  saveSetting,
  profileId,
}: {
  settings: Record<string, string>;
  saveSetting: (key: string, value: string | null) => Promise<void>;
  profileId: string;
}) {
  const [catalog, setCatalog] = useState<WritingSkill[]>([]);
  const [enabled, setEnabled] = useState<string[]>([]);
  const [stage, setStage] = useState('write');
  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [body, setBody] = useState('');
  const [showDistill, setShowDistill] = useState(false);
  const [sampleText, setSampleText] = useState('');
  const [distillRequest, setDistillRequest] = useState('');
  const [distilling, setDistilling] = useState(false);
  const [distillError, setDistillError] = useState('');
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState('');
  const load = useCallback(async () => {
    try {
      const value = await api.listWritingSkills();
      setCatalog(value.catalog);
      setEnabled(value.enabled);
    } catch (reason) {
      setMessage(`读取 Skill 失败：${String(reason)}`);
    }
  }, []);
  useEffect(() => { void load(); }, [load]);
  const save = async (nextCustom: WritingSkill[], nextEnabled: string[]) => {
    setBusy(true);
    setMessage('');
    try {
      await api.saveWritingSkills(nextCustom, nextEnabled);
      setEnabled(nextEnabled);
      setMessage('已保存。内置 Skill 为只读，支持按阶段启用或停用。');
    } catch (reason) {
      setMessage(`保存失败：${String(reason)}`);
    } finally {
      setBusy(false);
    }
  };
  const distill = async () => {
    if (!sampleText.trim()) return;
    setDistilling(true);
    setDistillError('');
    try {
      const skill = await api.distillWritingSkill(sampleText, distillRequest.trim() || null, stage, profileId);
      if (!name.trim()) setName(skill.name);
      setDescription(skill.description);
      setBody(skill.body);
      setShowDistill(false);
      setMessage(`已提炼「${skill.name}」，可调整后保存到本阶段。`);
    } catch (reason) {
      setDistillError(String(reason));
    } finally {
      setDistilling(false);
    }
  };
  const stageSkills = catalog.filter((item) => (item.stage || 'write') === stage);
  return (
    <section className="settings-section two-column writing-section">
      <div className="settings-form">
        <h3>阶段 Skill</h3>
        <div className="stage-tabs">
          {stageOrder.map((id) => (
            <button key={id} className={stage === id ? 'active' : ''} onClick={() => setStage(id)}>
              {stageLabels[id]}
              <small>{catalog.filter((item) => (item.stage || 'write') === id).length}</small>
            </button>
          ))}
        </div>
        <MultiSelect
          className="skill-list"
          ariaLabel={`${stageLabels[stage]}阶段 Skill`}
          emptyText="当前阶段暂无 Skill。"
          values={enabled}
          options={stageSkills.map((item) => ({
            value: item.name,
            label: item.name,
            description: `${item.builtin ? '内置 · 只读' : '自定义'} · ${item.description}`,
            action: !item.builtin ? (
              <button
                type="button"
                className="tiny"
                onClick={() => void save(
                  catalog.filter((entry) => entry.builtin || entry.name !== item.name),
                  enabled.filter((value) => value !== item.name),
                )}
              >
                删除
              </button>
            ) : undefined,
          }))}
          onChange={(_nextVisible, changedName, checked) => {
            const next = checked
              ? [...enabled, changedName]
              : enabled.filter((value) => value !== changedName);
            void save(catalog.filter((entry) => !entry.builtin), [...new Set(next)]);
          }}
        />
        {message && <p className="key-import-note">{message}</p>}
      </div>
      <div className="settings-form">
        <div className="toolbar-row" style={{ justifyContent: 'space-between' }}>
          <h3>添加自定义 Skill</h3>
          <button type="button" className="tiny" onClick={() => setShowDistill((v) => !v)}>样文提炼</button>
        </div>
        {showDistill && (
          <div className="diagnostic-card">
            <label>样文<textarea rows={3} value={sampleText} disabled={distilling} onChange={(event) => setSampleText(event.target.value)} placeholder="贴一段想学的文字，提炼成写作方法" /></label>
            <label>提炼侧重点（可空）<input value={distillRequest} disabled={distilling} onChange={(event) => setDistillRequest(event.target.value)} placeholder="例如：对白节奏与留白" /></label>
            {distillError && <p className="error-banner">{distillError}</p>}
            <button type="button" className="secondary" disabled={distilling || !sampleText.trim()} onClick={() => void distill()}>{distilling ? '提炼中…' : '提炼文风'}</button>
          </div>
        )}
        <div className="form-grid two">
          <label>名称<input value={name} onChange={(event) => setName(event.target.value)} placeholder="例如：雨夜描写" /></label>
          <label>阶段<Select value={stage} ariaLabel="Skill 阶段" onChange={setStage} options={stageOrder.map((id) => ({ value: id, label: stageLabels[id] }))} /></label>
        </div>
        <label>说明<input value={description} onChange={(event) => setDescription(event.target.value)} placeholder="适用场景" /></label>
        <label>正文<textarea className="code-input" rows={3} value={body} onChange={(event) => setBody(event.target.value)} placeholder="每行一条指令" /></label>
        <button className="primary" disabled={busy || !name.trim() || !body.trim()} onClick={() => void save([...catalog.filter((item) => !item.builtin && item.name !== name.trim()), { name: name.trim(), description: description.trim(), body: body.trim(), builtin: false, stage }], enabled)}><Plus size={15} />保存到本阶段</button>
        <h3>文风与阅读</h3>
        <label>默认文风提示<textarea rows={2} value={settings.writing_style ?? ''} onChange={(event) => void saveSetting('writing_style', event.target.value || null)} placeholder="例如：冷静克制、长句、环境描写优先" /></label>
        <div className="form-grid two">
          <label>每轮楼层上限<input type="number" min="1" max="20" value={settings.writing_floor_limit ?? '4'} onChange={(event) => void saveSetting('writing_floor_limit', event.target.value)} /></label>
          <label className="switch-row"><span><strong>启用审稿</strong><small>生成后复核</small></span><Switch label="启用审稿" checked={settings.writing_review === 'true'} onChange={(checked) => void saveSetting('writing_review', checked ? 'true' : 'false')} /></label>
        </div>
      </div>
    </section>
  );
}
