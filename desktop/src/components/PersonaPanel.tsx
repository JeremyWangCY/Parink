import { useEffect, useMemo, useRef, useState, type ChangeEvent } from 'react';
import { Check, ImageUp, Plus, Save, Trash2, UserRound, X } from './icons';
import { useConfirm } from './ConfirmDialog';

export interface UserPersona {
  id: string;
  name: string;
  description: string;
  avatar?: string;
}

function parsePersonas(settings: Record<string, string>): UserPersona[] {
  try {
    const raw = JSON.parse(settings.user_personas || '[]');
    if (Array.isArray(raw)) {
      const valid = raw.filter(
        (item): item is UserPersona =>
          Boolean(item && typeof item === 'object' && typeof item.id === 'string' && typeof item.name === 'string'),
      );
      if (valid.length > 0) return valid;
    }
  } catch {
    // 忽略损坏 JSON，回落旧字段
  }
  const fallbackName = (settings.user_name || '你').trim() || '你';
  const fallbackDesc = settings.persona ?? '';
  return [{
    id: 'default',
    name: fallbackName,
    description: fallbackDesc,
    avatar: settings.user_avatar || undefined,
  }];
}

/** 将用户选择的图片压缩为 ≤256px 方形头像 Data URL，避免大图片塞爆本地设置库。 */
async function fileToAvatarDataUrl(file: File): Promise<string> {
  const dataUrl = await new Promise<string>((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(String(reader.result || ''));
    reader.onerror = () => reject(new Error('读取图片失败'));
    reader.readAsDataURL(file);
  });
  return new Promise<string>((resolve) => {
    const img = new Image();
    img.onload = () => {
      const size = 256;
      const canvas = document.createElement('canvas');
      canvas.width = size;
      canvas.height = size;
      const ctx = canvas.getContext('2d');
      if (!ctx) { resolve(dataUrl); return; }
      const side = Math.min(img.width, img.height);
      const sx = (img.width - side) / 2;
      const sy = (img.height - side) / 2;
      ctx.drawImage(img, sx, sy, side, side, 0, 0, size, size);
      try {
        resolve(canvas.toDataURL('image/webp', 0.85));
      } catch {
        resolve(canvas.toDataURL('image/jpeg', 0.85));
      }
    };
    img.onerror = () => resolve(dataUrl);
    img.src = dataUrl;
  });
}

interface Props {
  settings: Record<string, string>;
  saveSetting: (key: string, value: string | null) => Promise<void>;
  notify: (message: string) => void;
}

/** 人设管理页：支持多个人设切换、增删改与自定义图片头像，切换时自动同步到 user_name / persona。 */
export function PersonaPanel({ settings, saveSetting, notify }: Props) {
  const confirm = useConfirm();
  const fileRef = useRef<HTMLInputElement | null>(null);
  const initialList = useMemo(() => parsePersonas(settings), [settings.user_personas, settings.user_name, settings.persona, settings.user_avatar]);
  const [personas, setPersonas] = useState<UserPersona[]>(initialList);
  const [activeId, setActiveId] = useState<string>(() => {
    const saved = settings.active_persona_id;
    return saved && initialList.some((p) => p.id === saved) ? saved : initialList[0].id;
  });
  const [editingId, setEditingId] = useState<string>(() => activeId);
  const [saving, setSaving] = useState(false);

  useEffect(() => {
    setPersonas(initialList);
    const nextActive = settings.active_persona_id && initialList.some((p) => p.id === settings.active_persona_id)
      ? settings.active_persona_id
      : initialList[0].id;
    setActiveId(nextActive);
    setEditingId((curr) => (initialList.some((p) => p.id === curr) ? curr : nextActive));
  }, [initialList, settings.active_persona_id]);

  const current = personas.find((item) => item.id === editingId) ?? personas[0];

  const persistAll = async (nextList: UserPersona[], nextActiveId: string, toast?: string) => {
    setSaving(true);
    try {
      const active = nextList.find((item) => item.id === nextActiveId) ?? nextList[0];
      setPersonas(nextList);
      setActiveId(active.id);
      await Promise.all([
        saveSetting('user_personas', JSON.stringify(nextList)),
        saveSetting('active_persona_id', active.id),
        saveSetting('user_name', active.name.trim() || '你'),
        saveSetting('persona', active.description.trim() || null),
        saveSetting('user_avatar', active.avatar || null),
      ]);
      if (toast) notify(toast);
    } finally {
      setSaving(false);
    }
  };

  const updateCurrent = (patch: Partial<UserPersona>) => {
    setPersonas((list) => list.map((item) => (item.id === current.id ? { ...item, ...patch } : item)));
  };

  const addPersona = () => {
    const id = `persona-${Date.now().toString(36)}`;
    const created: UserPersona = { id, name: `新人设 ${personas.length + 1}`, description: '' };
    setPersonas((list) => [...list, created]);
    setEditingId(id);
  };

  const removePersona = async (target: UserPersona) => {
    if (personas.length <= 1) {
      notify('至少保留一个人设');
      return;
    }
    const ok = await confirm({
      title: '删除人设',
      message: `删除人设「${target.name}」？`,
      confirmLabel: '确认删除',
      tone: 'danger',
    });
    if (!ok) return;
    const nextList = personas.filter((item) => item.id !== target.id);
    const nextActive = activeId === target.id ? nextList[0].id : activeId;
    setEditingId(nextActive);
    await persistAll(nextList, nextActive, `已删除人设「${target.name}」`);
  };

  const onAvatarPick = async (event: ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.[0];
    event.target.value = '';
    if (!file) return;
    try {
      const avatar = await fileToAvatarDataUrl(file);
      updateCurrent({ avatar });
    } catch (reason) {
      notify(`读取头像失败：${String(reason)}`);
    }
  };

  return (
    <section className="settings-section two-column persona-section">
      <div className="settings-form">
        <div className="toolbar-row" style={{ justifyContent: 'space-between' }}>
          <h3>人设列表（{personas.length}）</h3>
          <button type="button" className="primary" onClick={addPersona}>
            <Plus size={15} />新建人设
          </button>
        </div>
        <div className="persona-list">
          {personas.map((item) => {
            const isActive = item.id === activeId;
            const isEditing = item.id === current.id;
            return (
              <div key={item.id} className={`persona-row${isEditing ? ' selected' : ''}`}>
                <button type="button" className="persona-row-main" onClick={() => setEditingId(item.id)}>
                  <span className="persona-avatar">
                    {item.avatar ? <img src={item.avatar} alt={item.name} /> : (item.name.trim()[0] || <UserRound size={16} />)}
                  </span>
                  <span className="persona-row-copy">
                    <strong>
                      {item.name || '未命名人设'}
                      {isActive && <span className="pill" style={{ marginLeft: 6 }}>当前使用</span>}
                    </strong>
                    {item.description.trim() && <small>{item.description.trim().slice(0, 40)}</small>}
                  </span>
                </button>
                <div className="persona-row-actions">
                  {!isActive && (
                    <button
                      type="button"
                      className="tiny"
                      disabled={saving}
                      onClick={() => void persistAll(personas, item.id, `已切换当前人设为「${item.name}」`)}
                    >
                      <Check size={13} />启用
                    </button>
                  )}
                  {personas.length > 1 && (
                    <button
                      type="button"
                      className="icon-button"
                      aria-label={`删除人设 ${item.name}`}
                      onClick={() => void removePersona(item)}
                    >
                      <Trash2 size={14} />
                    </button>
                  )}
                </div>
              </div>
            );
          })}
        </div>
      </div>

      {current && (
        <div className="settings-form">
          <input
            ref={fileRef}
            type="file"
            accept="image/*"
            style={{ display: 'none' }}
            onChange={(event) => void onAvatarPick(event)}
          />
          <h3>编辑人设</h3>
          <div className="persona-avatar-editor">
            <span className="persona-avatar large">
              {current.avatar ? <img src={current.avatar} alt={current.name} /> : (current.name.trim()[0] || <UserRound size={24} />)}
            </span>
            <div className="persona-avatar-actions">
              <div className="persona-avatar-upload"><button type="button" className="secondary" onClick={() => fileRef.current?.click()}><ImageUp size={14} />{current.avatar ? '更换头像' : '上传头像'}</button><small>JPG/PNG，建议 1:1</small></div>
              {current.avatar && (
                <button type="button" className="tiny" onClick={() => updateCurrent({ avatar: undefined })}>
                  <X size={13} />清除
                </button>
              )}
            </div>
          </div>
          <label>
            名称
            <input
              value={current.name}
              onChange={(event) => updateCurrent({ name: event.target.value })}
              placeholder="例如：调查员 / 你"
            />
          </label>
          <label>
            人设描述
            <textarea
              rows={9}
              value={current.description}
              onChange={(event) => updateCurrent({ description: event.target.value })}
              placeholder="外貌、身份、性格、能力、说话方式…"
            />
          </label>
          <footer className="section-actions">
            {current.id !== activeId && (
              <button
                type="button"
                className="secondary"
                disabled={saving}
                onClick={() => void persistAll(personas, current.id, `已保存并启用人设「${current.name}」`)}
              >
                <Check size={15} />保存并设为当前
              </button>
            )}
            <button
              type="button"
              className="primary"
              disabled={saving}
              onClick={() => void persistAll(personas, activeId, `人设「${current.name}」已保存`)}
            >
              <Save size={15} />{saving ? '保存中…' : '保存人设'}
            </button>
          </footer>
        </div>
      )}
    </section>
  );
}
