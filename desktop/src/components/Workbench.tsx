import { useEffect, useMemo, useRef, useState, type ChangeEvent } from 'react';
import { BookOpen, CheckCircle2, FileJson, Globe, Layers3, LoaderCircle, Plus, RotateCcw, RefreshCw, Save, Sparkles, Trash2, Upload, X, XCircle } from './icons';
import { Segmented } from './Segmented';
import { Select } from './Select';
import { StatusLight } from './StatusLight';
import { Switch } from './Switch';
import { api } from '../lib/api';
import type {
  CardProfile, CardSummary, Inventory, ModelProfile, PresetListEntry, PresetWorkbenchState,
  SheetListEntry, SheetWorkbenchDraft, StepStatus, WorkbenchExternalDraft, WorkbenchResult, WorkbenchTrialResult, WorldbookSummary, WorldbookWorkbenchState,
} from '../types';
import { FIXED_ACCEPT_TITLES, failureSummary, groupReviewItems, hasResumePoint, pendingSteps, stepStatusMap, WORKBENCH_STEPS } from '../lib/workbench';
import { auditExternalCard, auditExternalWorldbook } from '../lib/workbenchAudit';
import { splitKeys } from '../lib/worldbook';
import { uia, UIA_IDS } from '../lib/uia';

type TargetKind = 'card' | 'preset' | 'worldbook' | 'sheet';

interface WorkbenchPresetItem {
  id: string;
  name: string;
  builtin?: boolean;
  prompt: string;
}

const BUILTIN_WB_PRESETS: WorkbenchPresetItem[] = [
  {
    id: 'builtin:default',
    name: '默认规范（内置）',
    builtin: true,
    prompt: '遵循 GoRP 工作台内置规范：先立目标/红线/验收，严守原素材事实与零抢话底线，按任务按需调用 read_skill 查阅对应专项规范并执行无损改造。',
  },
  {
    id: 'builtin:none',
    name: '自定义（不开预设）',
    builtin: true,
    prompt: '',
  },
];

const WB_PRESETS_KEY = 'gorp_workbench_custom_presets_v1';

function loadCustomWbPresets(): WorkbenchPresetItem[] {
  try {
    const raw = localStorage.getItem(WB_PRESETS_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw) as unknown;
    if (!Array.isArray(parsed)) return [];
    return parsed.filter((x): x is WorkbenchPresetItem =>
      Boolean(x && typeof x === 'object' && typeof (x as WorkbenchPresetItem).id === 'string' && typeof (x as WorkbenchPresetItem).name === 'string'));
  } catch {
    return [];
  }
}

interface Props {
  open: boolean;
  cardId: string | null;
  cards?: CardSummary[];
  profiles: ModelProfile[];
  onClose: () => void;
  notify: (message: string) => void;
  onSaved: () => Promise<void>;
}

function statusBadge(status: StepStatus | undefined, running: boolean) {
  if (running) return <LoaderCircle size={14} className="spin" />;
  switch (status?.state) {
    case 'success': return <CheckCircle2 size={14} />;
    case 'degraded': return <XCircle size={14} />;
    case 'failed': return <XCircle size={14} />;
    case 'running': return <LoaderCircle size={14} className="spin" />;
    default: return null;
  }
}

function statusText(status: StepStatus | undefined): string {
  switch (status?.state) {
    case 'success': return '成功';
    case 'degraded': return '降级';
    case 'failed': return '失败';
    case 'running': return '进行中';
    default: return '';
  }
}

export function Workbench({ open, cardId, cards = [], profiles, onClose, notify, onSaved }: Props) {
  const [targetKind, setTargetKind] = useState<TargetKind>('card');
  const [activeCardId, setActiveCardId] = useState<string>(cardId ?? cards[0]?.id ?? '');
  const [profile, setProfile] = useState<CardProfile | null>(null);
  const [inventory, setInventory] = useState<Inventory | null>(null);
  const [presets, setPresets] = useState<PresetListEntry[]>([]);
  const [presetName, setPresetName] = useState('');
  const [presetState, setPresetState] = useState<PresetWorkbenchState | null>(null);
  const [worldbooks, setWorldbooks] = useState<WorldbookSummary[]>([]);
  const [bookName, setBookName] = useState('');
  const [bookState, setBookState] = useState<WorldbookWorkbenchState | null>(null);
  const [sheetTemplates, setSheetTemplates] = useState<SheetListEntry[]>([]);
  const [sheetName, setSheetName] = useState('__new__');
  const [sheetRefCardId, setSheetRefCardId] = useState('');
  const [sheetRefBookName, setSheetRefBookName] = useState('');
  const [sheetDraft, setSheetDraft] = useState<SheetWorkbenchDraft | null>(null);
  const [sheetSaveName, setSheetSaveName] = useState('');
  const [profileId, setProfileId] = useState(profiles[0]?.id ?? '');
  const [wbPresetId, setWbPresetId] = useState<string>('builtin:default');
  const [customWbPresets, setCustomWbPresets] = useState<WorkbenchPresetItem[]>(() => loadCustomWbPresets());
  const [newWbPresetName, setNewWbPresetName] = useState('');
  const [webSearch, setWebSearch] = useState(false);
  const [request, setRequest] = useState('');
  const [busy, setBusy] = useState('');
  const [lastOutput, setLastOutput] = useState('');
  const [lastError, setLastError] = useState('');
  const [tab, setTab] = useState(WORKBENCH_STEPS[0].id);
  const [extName, setExtName] = useState('');
  const [extSource, setExtSource] = useState('');
  const [extDraft, setExtDraft] = useState<WorkbenchExternalDraft | null>(null);
  const [extSelected, setExtSelected] = useState<boolean[]>([]);
  const [trialResult, setTrialResult] = useState<WorkbenchTrialResult | null>(null);
  const extFileRef = useRef<HTMLInputElement | null>(null);
  const isNewCard = targetKind === 'card' && activeCardId === '__new__';
  const isNewBook = targetKind === 'worldbook' && bookName === '__new__';
  const isExternalNew = isNewCard || isNewBook;

  const allWbPresets = useMemo(() => [...BUILTIN_WB_PRESETS, ...customWbPresets], [customWbPresets]);
  const activeWbPreset = useMemo(() => allWbPresets.find((p) => p.id === wbPresetId) ?? BUILTIN_WB_PRESETS[0], [allWbPresets, wbPresetId]);

  const effectiveRequest = () => {
    const parts: string[] = [];
    if (activeWbPreset.prompt.trim()) parts.push(activeWbPreset.prompt.trim());
    if (webSearch) parts.push('【允许联网检索】涉及外部原作、历史世界观或百科细节时，请优先基于真实准确设定整理，不要凭空编造。');
    if (request.trim()) parts.push(request.trim());
    return parts.join('\n\n');
  };

  const saveCustomWbPreset = () => {
    const name = newWbPresetName.trim();
    const prompt = request.trim();
    if (!name || !prompt) { notify('请填写预设名和额外要求内容'); return; }
    const nextItem: WorkbenchPresetItem = { id: `custom:${Date.now()}`, name, prompt };
    const next = [...customWbPresets, nextItem];
    setCustomWbPresets(next);
    try { localStorage.setItem(WB_PRESETS_KEY, JSON.stringify(next)); } catch {}
    setWbPresetId(nextItem.id);
    setNewWbPresetName('');
    notify(`已保存改造预设「${name}」`);
  };

  const deleteCustomWbPreset = () => {
    if (activeWbPreset.builtin) return;
    const next = customWbPresets.filter((p) => p.id !== activeWbPreset.id);
    setCustomWbPresets(next);
    try { localStorage.setItem(WB_PRESETS_KEY, JSON.stringify(next)); } catch {}
    setWbPresetId('builtin:default');
    notify(`已删除改造预设「${activeWbPreset.name}」`);
  };

  useEffect(() => {
    if (!open) return;
    const nextCard = cardId ?? cards[0]?.id ?? '';
    setActiveCardId(nextCard);
    if (!nextCard && targetKind === 'card') setTargetKind('preset');
    setBusy(''); setLastOutput(''); setLastError('');
    void api.listPresets().then((list) => {
      setPresets(list);
      setPresetName((cur) => cur && list.some((p) => p.name === cur) ? cur : (list.find((p) => p.active)?.name ?? list[0]?.name ?? ''));
    }).catch(() => undefined);
    void api.listWorldbooks().then((list) => {
      setWorldbooks(list);
      setBookName((cur) => cur && list.some((w) => w.name === cur) ? cur : (list[0]?.name ?? ''));
    }).catch(() => undefined);
    void api.listSheets().then((list) => {
      setSheetTemplates(list);
      setSheetName((cur) => cur && (cur === '__new__' || list.some((s) => s.name === cur)) ? cur : (list.find((s) => s.active)?.name ?? '__new__'));
    }).catch(() => undefined);
  }, [open, cardId, cards, notify]);

  useEffect(() => {
    if (!open || targetKind !== 'card' || !activeCardId || activeCardId === '__new__') return;
    void Promise.all([api.workbenchProfile(activeCardId), api.workbenchInventory(activeCardId)])
      .then(([nextProfile, nextInventory]) => { setProfile(nextProfile); setInventory(nextInventory); })
      .catch((error) => notify(String(error)));
  }, [open, targetKind, activeCardId, notify]);

  useEffect(() => {
    if (!open || targetKind !== 'preset' || !presetName) return;
    void api.workbenchPresetProfile(presetName)
      .then(setPresetState)
      .catch((error) => notify(String(error)));
  }, [open, targetKind, presetName, notify]);

  useEffect(() => {
    if (!open || targetKind !== 'worldbook' || !bookName || bookName === '__new__') return;
    void api.workbenchBookProfile(bookName)
      .then(setBookState)
      .catch((error) => notify(String(error)));
  }, [open, targetKind, bookName, notify]);

  if (!open) return null;
  const statuses = stepStatusMap(profile?.stepStatuses ?? []);

  const run = async (step: string, force = false) => {
    if (!activeCardId) return;
    if (!profileId) { notify('请先选择工作台模型'); return; }
    setBusy(step); setLastError('');
    try {
      const combinedReq = effectiveRequest();
      const result: WorkbenchResult = step === 'init'
        ? await api.workbenchInit(activeCardId, profileId, combinedReq, force, webSearch)
        : await api.workbenchRun(activeCardId, profileId, step, combinedReq, webSearch);
      setProfile(result.profile); setLastOutput(result.output);
      setTab(step === 'init' ? 'review_fix' : step);
      const degraded = result.degraded ?? [];
      if (degraded.length > 0) {
        const summary = failureSummary(result.profile.stepStatuses ?? [], degraded);
        setLastError(summary);
        notify(`有 ${degraded.length} 步降级：${summary}`);
      } else {
        const resumed = step === 'init' && (result.ran ?? []).length < pendingSteps(result.profile.stepStatuses ?? [], true).length;
        notify(`${WORKBENCH_STEPS.find((item) => item.id === step)?.label ?? '工作台'}完成${resumed ? '（已跳过已完成步骤）' : ''}`);
      }
    } catch (error) { setLastError(String(error)); notify(`工作台失败：${String(error)}`); }
    finally { setBusy(''); }
  };

  const runPreset = async () => {
    if (!presetName) return;
    if (!profileId) { notify('请先选择工作台模型'); return; }
    setBusy('preset_run'); setLastError('');
    try {
      const next = await api.workbenchPresetRun(presetName, profileId, effectiveRequest(), webSearch);
      setPresetState(next);
      await onSaved();
      notify(`预设「${presetName}」改造完成`);
    } catch (error) { setLastError(String(error)); notify(`预设改造失败：${String(error)}`); }
    finally { setBusy(''); }
  };

  const savePreset = async (override?: PresetWorkbenchState['profile']) => {
    const target = override ?? presetState?.profile;
    if (!presetName || !target) return;
    setBusy('save');
    try {
      const next = await api.workbenchPresetSave(presetName, target);
      setPresetState(next);
      await onSaved();
      notify('预设工作台方案已保存');
    } catch (error) { notify(`保存失败：${String(error)}`); }
    finally { setBusy(''); }
  };

  const runBook = async () => {
    if (!bookName) return;
    if (!profileId) { notify('请先选择工作台模型'); return; }
    setBusy('book_run'); setLastError('');
    try {
      const next = await api.workbenchBookRun(bookName, profileId, effectiveRequest(), webSearch);
      setBookState(next);
      await onSaved();
      notify(`世界书「${bookName}」改造完成`);
    } catch (error) { setLastError(String(error)); notify(`世界书改造失败：${String(error)}`); }
    finally { setBusy(''); }
  };

  const runSheet = async () => {
    if (!profileId) { notify('请先选择工作台模型'); return; }
    setBusy('sheet_run'); setLastError('');
    try {
      const draft = await api.workbenchSheetRun({
        name: sheetName === '__new__' ? null : sheetName,
        profileId,
        refCardId: sheetRefCardId || null,
        refBookName: sheetRefBookName || null,
        request: effectiveRequest(),
      });
      setSheetDraft(draft);
      setSheetSaveName(draft.name);
      notify(`表格模板「${draft.name}」生成完成（共 ${draft.sheets.length} 张表）`);
    } catch (error) { setLastError(String(error)); notify(`表格定制失败：${String(error)}`); }
    finally { setBusy(''); }
  };

  const saveSheetDraft = async () => {
    if (!sheetDraft) return;
    const finalName = sheetSaveName.trim() || sheetDraft.name;
    setBusy('sheet_save');
    try {
      const savedName = await api.workbenchSheetApply(finalName, sheetDraft.sheets, true);
      const list = await api.listSheets();
      setSheetTemplates(list);
      setSheetName(savedName);
      notify(`已保存并启用表格模板「${savedName}」`);
      await onSaved();
    } catch (error) { notify(`保存表格失败：${String(error)}`); }
    finally { setBusy(''); }
  };

  const saveBook = async (override?: WorldbookWorkbenchState['profile']) => {
    const target = override ?? bookState?.profile;
    if (!bookName || !target) return;
    setBusy('save');
    try {
      const next = await api.workbenchBookSave(bookName, target);
      setBookState(next);
      await onSaved();
      notify('世界书工作台方案已保存');
    } catch (error) { notify(`保存失败：${String(error)}`); }
    finally { setBusy(''); }
  };

  const patch = (next: Partial<CardProfile>) => setProfile((current) => current ? { ...current, ...next } : current);
  const save = async () => {
    if (!activeCardId || !profile) return;
    setBusy('save');
    try { setProfile(await api.workbenchSave(activeCardId, profile)); await onSaved(); notify('工作台结果已保存，后续生成将应用阶段要求'); }
    catch (error) { notify(`保存失败：${String(error)}`); }
    finally { setBusy(''); }
  };

  const importExternalFile = async (event: ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.[0];
    event.target.value = '';
    if (!file) return;
    try {
      const text = await file.text();
      setExtSource(text);
      if (!extName.trim()) {
        setExtName(file.name.replace(/\.[^.]+$/, ''));
      }
      notify(`已载入外部素材「${file.name}」`);
    } catch (error) {
      notify(`读取文件失败：${String(error)}`);
    }
  };

  const runExternalCreate = async () => {
    const kind = targetKind === 'card' ? 'card' : 'worldbook';
    if (!profileId) { notify('请先选择工作台模型'); return; }
    if (!extName.trim()) { notify(`请填写新${kind === 'card' ? '角色卡' : '世界书'}名称`); return; }
    if (!extSource.trim() && !request.trim()) { notify('请粘贴外部素材、导入文件，或在额外要求中说明主题'); return; }
    setBusy('external_create'); setLastError('');
    try {
      const draft = await api.workbenchCreateFromSource(kind, extName.trim(), extSource, profileId, effectiveRequest(), webSearch);
      setExtDraft(draft);
      setExtSelected(draft.entries.map(() => true));
      notify(`已生成${kind === 'card' ? '角色卡' : '世界书'}预览${draft.webUsed ? '（已结合联网检索）' : ''}`);
    } catch (error) {
      setLastError(String(error));
      notify(`生成失败：${String(error)}`);
    } finally {
      setBusy('');
    }
  };

  const patchExtEntry = (index: number, patchObj: Partial<WorkbenchExternalDraft['entries'][number]>) => {
    setExtDraft((cur) => {
      if (!cur) return cur;
      const entries = cur.entries.map((item, idx) => (idx === index ? { ...item, ...patchObj } : item));
      return { ...cur, entries };
    });
  };

  const saveExternalDraft = async () => {
    if (!extDraft) return;
    const adoptedEntries = extDraft.entries.filter((_, idx) => extSelected[idx] !== false);
    if (extDraft.kind === 'worldbook' && adoptedEntries.length === 0) {
      notify('请至少勾选 1 条要采纳的世界书条目');
      return;
    }
    setBusy('external_save');
    try {
      if (extDraft.kind === 'worldbook') {
        await api.writeWorldbook(extDraft.name, adoptedEntries);
        const list = await api.listWorldbooks();
        setWorldbooks(list);
        setBookName(extDraft.name);
        setExtDraft(null);
        setExtSelected([]);
        setExtName('');
        setExtSource('');
        await onSaved();
        notify(`已保存新世界书「${extDraft.name}」（${adoptedEntries.length} 条）`);
      } else if (extDraft.cardRaw) {
        const rawClone = structuredClone(extDraft.cardRaw) as { data?: Record<string, unknown> };
        if (rawClone.data) {
          rawClone.data.character_book = adoptedEntries.length > 0
            ? {
                name: `${extDraft.name} 世界书`,
                entries: adoptedEntries.map((entry, idx) => ({
                  id: entry.id ?? idx + 1,
                  keys: entry.keys,
                  secondary_keys: entry.secondaryKeys,
                  comment: entry.comment,
                  content: entry.content,
                  constant: entry.constant,
                  selective: entry.selective,
                  enabled: entry.enabled,
                  position: entry.position,
                  insertion_order: entry.insertionOrder,
                })),
              }
            : null;
        }
        const created = await api.importCard(rawClone);
        await onSaved();
        setActiveCardId(created.id);
        setExtDraft(null);
        setExtSelected([]);
        setExtName('');
        setExtSource('');
        notify(`已保存新角色卡「${created.name}」`);
      }
    } catch (error) {
      notify(`保存失败：${String(error)}`);
    } finally {
      setBusy('');
    }
  };
  const passed = (profile?.review ?? []).filter((item) => item.pass).length;
  const statusesList = profile?.stepStatuses ?? [];
  const resumePending = pendingSteps(statusesList);
  const canResume = hasResumePoint(statusesList) && resumePending.length > 0;
  const failedIds = statusesList.filter((status) => status.state === 'degraded' || status.state === 'failed').map((status) => status.id);

  const runTrial = async (cardRaw?: Record<string, unknown> | null) => {
    if (!profileId) { notify('请先选择工作台模型'); return; }
    setBusy('trial'); setLastError('');
    try {
      const res = await api.workbenchTrialRun(profileId, {
        cardId: cardRaw ? undefined : activeCardId,
        cardRaw: cardRaw ?? undefined,
      });
      setTrialResult(res);
      const passedCount = res.checks.filter((c) => c.pass).length;
      notify(`试跑完成（${passedCount}/${res.checks.length} 项通过 · ${(res.elapsedMs / 1000).toFixed(1)}s）`);
    } catch (error) {
      setLastError(String(error));
      notify(`试跑失败：${String(error)}`);
    } finally {
      setBusy('');
    }
  };

  const sharedExtraControls = (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
      <div style={{ display: 'flex', gap: 6, alignItems: 'center' }}>
        <div style={{ flex: 1, minWidth: 0 }}>
          <Select
            value={wbPresetId}
            onChange={setWbPresetId}
            ariaLabel="改造预设"
            options={allWbPresets.map((p) => ({ value: p.id, label: p.name }))}
          />
        </div>
        {!activeWbPreset.builtin && (
          <button type="button" className="icon-button" title="删除自定义改造预设" onClick={deleteCustomWbPreset}><Trash2 size={14} /></button>
        )}
      </div>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', fontSize: 13 }}>
        <span style={{ display: 'inline-flex', alignItems: 'center', gap: 6 }}><Globe size={14} />联网检索</span>
        <Switch label="联网检索" checked={webSearch} onChange={setWebSearch} />
      </div>
      <label className="workbench-request">
        <span>额外要求</span>
        <textarea
          {...uia(UIA_IDS.workbench.request, '额外要求')}
          rows={3}
          value={request}
          onChange={(event) => setRequest(event.target.value)}
          placeholder="粘贴素材或补充要求"
        />
      </label>
      <div style={{ display: 'flex', gap: 6 }}>
        <input
          value={newWbPresetName}
          onChange={(e) => setNewWbPresetName(e.target.value)}
          placeholder="存为新改造预设名"
          style={{ flex: 1, minWidth: 0 }}
        />
        <button type="button" className="secondary" onClick={saveCustomWbPreset}><Plus size={13} />存预设</button>
      </div>
    </div>
  );

  return <div className="workbench-backdrop" onMouseDown={(event) => { if (event.target === event.currentTarget) onClose(); }}>
    <section className="workbench-dialog" role="dialog" aria-modal="true" {...uia(UIA_IDS.workbench.root, '工作台')}>
      <header className="workbench-header">
        <div className="workbench-header-top">
          <h2>工作台</h2>
          <Segmented
            value={targetKind}
            onChange={(v) => setTargetKind(v as TargetKind)}
            ariaLabel="工作台改造对象"
            options={[
              { value: 'card', label: '角色卡' },
              { value: 'preset', label: '预设' },
              { value: 'worldbook', label: '世界书' },
              { value: 'sheet', label: '表格' },
            ]}
          />
          <button className="icon-button workbench-close-btn" {...uia(UIA_IDS.workbench.close, '关闭工作台')} onClick={onClose}><X size={18} /></button>
        </div>
        <div className="workbench-head-actions">
          <Select
            value={profileId}
            onChange={setProfileId}
            ariaLabel="工作台模型"
            options={[
              { value: '', label: '选择模型' },
              ...profiles.map((item) => ({ value: item.id, label: `${item.name} · ${item.model}` })),
            ]}
          />
          {isExternalNew && (
            <button className="workbench-init" disabled={Boolean(busy) || !profileId || !extName.trim()} onClick={() => void runExternalCreate()}>
              {busy === 'external_create' ? <LoaderCircle size={15} className="spin" /> : <Sparkles size={15} />}
              生成{targetKind === 'card' ? '角色卡' : '世界书'}预览
            </button>
          )}
          {targetKind === 'card' && !isNewCard && (
            <>
              <button className="workbench-init" {...uia(UIA_IDS.workbench.init, '一键初始化')} disabled={Boolean(busy) || !profileId || !activeCardId} onClick={() => void run('init')}>{busy === 'init' ? <LoaderCircle size={15} className="spin" /> : <Sparkles size={15} />}一键初始化</button>
              {canResume && <button className="workbench-resume" {...uia(UIA_IDS.workbench.resume, '续跑未完成步骤')} disabled={Boolean(busy) || !profileId} title={`待完成：${resumePending.map((id) => WORKBENCH_STEPS.find((step) => step.id === id)?.label ?? id).join('、')}`} onClick={() => void run('init')}>{busy === 'init' ? <LoaderCircle size={15} className="spin" /> : <RotateCcw size={15} />}续跑（{resumePending.length} 步）</button>}
              {canResume && <button className="workbench-restart" {...uia(UIA_IDS.workbench.restart, '重跑全部步骤')} disabled={Boolean(busy) || !profileId} title="忽略已完成步骤，从头重跑全部步骤" onClick={() => void run('init', true)}><RefreshCw size={14} />重跑全部</button>}
            </>
          )}
          {targetKind === 'preset' && (
            <button className="workbench-init" disabled={Boolean(busy) || !profileId || !presetName} onClick={() => void runPreset()}>{busy === 'preset_run' ? <LoaderCircle size={15} className="spin" /> : <Sparkles size={15} />}一键改造预设</button>
          )}
          {targetKind === 'worldbook' && !isNewBook && (
            <button className="workbench-init" disabled={Boolean(busy) || !profileId || !bookName} onClick={() => void runBook()}>{busy === 'book_run' ? <LoaderCircle size={15} className="spin" /> : <Sparkles size={15} />}一键改造世界书</button>
          )}
          {targetKind === 'sheet' && (
            <button className="workbench-init" disabled={Boolean(busy) || !profileId} onClick={() => void runSheet()}>{busy === 'sheet_run' ? <LoaderCircle size={15} className="spin" /> : <Sparkles size={15} />}一键定制表格</button>
          )}
        </div>
      </header>
      {targetKind === 'card' && (
        <div className="workbench-body">
          {lastError && <div className="workbench-error" role="alert"><XCircle size={15} /><div><strong>上一步执行失败，已降级保留旧值</strong><p>{lastError}</p></div><button className="icon-button" onClick={() => setLastError('')}><X size={15} /></button></div>}
          {!lastError && failedIds.length > 0 && <div className="workbench-error" role="alert"><XCircle size={15} /><div><strong>{failedIds.length} 个步骤降级，已保留旧值</strong><p>{failureSummary(statusesList, failedIds)}</p></div></div>}
          <aside className="workbench-rail">
            <Select
              value={activeCardId}
              onChange={(val) => { setActiveCardId(val); setExtDraft(null); }}
              ariaLabel="选择角色卡"
              options={[
                { value: '__new__', label: '＋ 从外部素材新建角色卡' },
                ...cards.map((c) => ({ value: c.id, label: c.name })),
              ]}
            />
            {!isNewCard && inventory && <article className="inventory-card"><strong>盘点 · {inventory.kind}</strong><p>{inventory.facts.slice(1, 5).join(' · ')}</p><div>{inventory.entries} 世界书条目 · {inventory.openings} 开场白 · {inventory.regex} 正则</div>{inventory.markers.length > 0 && <small>协议：{inventory.markers.join(' / ')}</small>}</article>}
            {!isNewCard && <div className="workbench-steps" role="tablist" {...uia(UIA_IDS.workbench.steps, '工作台步骤')}>{WORKBENCH_STEPS.map((item) => {
              const status = statuses[item.id];
              return <button key={item.id} role="tab" aria-selected={tab === item.id} {...uia(`${UIA_IDS.workbench.stepPrefix}${item.id}`, item.label)} className={tab === item.id ? 'active' : ''} onClick={() => setTab(item.id)}>
                <span>{item.label} {statusBadge(status, busy === item.id)}</span>
                <small>{item.hint}{statusText(status) ? ` · ${statusText(status)}` : ''}{status?.reason ? `：${status.reason}` : ''}</small>
              </button>;
            })}</div>}
            {sharedExtraControls}
          </aside>
          <main className="workbench-main">
            {isNewCard ? (
              <ExternalSourcePanel
                kind="card"
                name={extName}
                source={extSource}
                draft={extDraft?.kind === 'card' ? extDraft : null}
                selected={extSelected}
                trialResult={trialResult}
                busy={busy}
                fileRef={extFileRef}
                onNameChange={setExtName}
                onSourceChange={setExtSource}
                onToggleEntry={(idx, checked) => setExtSelected((cur) => cur.map((v, i) => (i === idx ? checked : v)))}
                onPatchEntry={patchExtEntry}
                onImportFile={importExternalFile}
                onGenerate={() => { setTrialResult(null); void runExternalCreate(); }}
                onTrial={() => void runTrial(extDraft?.cardRaw)}
                onSave={() => void saveExternalDraft()}
              />
            ) : (
              <>
                {profile?.review.length ? <div className={`review-banner ${profile.review.every((item) => item.pass) ? 'pass' : 'fail'}`}>{profile.review.every((item) => item.pass) ? <CheckCircle2 size={16} /> : <XCircle size={16} />}<span>{passed}/{profile.review.length} 项通过</span><button onClick={() => setTab('review_fix')}>查看验收</button></div> : null}
                {tab === 'inventory' && <InventoryPanel inventory={inventory} />}
                {tab === 'read_analyze' && profile && <ReadAnalyzePanel profile={profile} onChange={patch} onRun={() => void run('read_analyze')} busy={busy === 'read_analyze'} />}
                {tab === 'sheets_guide' && profile && <SheetsGuidePanel profile={profile} onChange={patch} onRun={() => void run('sheets_guide')} busy={busy === 'sheets_guide'} />}
                {tab === 'book' && <BookPanel profile={profile} onRun={() => void run('book')} busy={busy === 'book'} />}
                {tab === 'regex_opening' && <RegexOpeningPanel profile={profile} onRun={() => void run('regex_opening')} busy={busy === 'regex_opening'} />}
                {tab === 'review_fix' && <VerifyList profile={profile} onRun={() => void run('review_fix')} onTrial={() => void runTrial()} trialResult={trialResult} busy={busy === 'review_fix'} trialBusy={busy === 'trial'} />}
                {tab === 'save' && <section className="workbench-panel"><h3>保存</h3><div className="section-actions"><button className="primary" disabled={Boolean(busy)} onClick={() => void save()}><Save size={15} />保存工作台结果</button></div></section>}
                {lastOutput && <details className="workbench-output"><summary>本步原始输出</summary><pre>{lastOutput}</pre></details>}
              </>
            )}
          </main>
        </div>
      )}
      {targetKind === 'preset' && (
        <div className="workbench-body">
          <aside className="workbench-rail">
            <Select
              value={presetName}
              onChange={setPresetName}
              ariaLabel="选择预设"
              options={presets.length ? presets.map((p) => ({ value: p.name, label: p.active ? `${p.name}（当前）` : p.name })) : [{ value: '', label: '暂无预设' }]}
            />
            {presetState && (
              <article className="inventory-card">
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                  <strong>启用改造叠加</strong>
                  <Switch
                    checked={presetState.profile.enabled}
                    onChange={(enabled) => void savePreset({ ...presetState.profile, enabled })}
                  />
                </div>
                <div>{presetState.promptsCount} 提示词条目 · {presetState.regexCount} 正则</div>
                <small>{presetState.oldTags.length ? `旧标签：${presetState.oldTags.join(' / ')}` : '无旧核心标签残留'}</small>
              </article>
            )}
            {sharedExtraControls}
          </aside>
          <main className="workbench-main">
            {!presetState ? <div className="empty-state"><h3>暂无预设</h3></div> : (
              <>
                {presetState.profile.review.length > 0 && (
                  <div className={`review-banner ${presetState.profile.review.every((r) => r.pass) ? 'pass' : 'fail'}`}>
                    {presetState.profile.review.every((r) => r.pass) ? <CheckCircle2 size={16} /> : <XCircle size={16} />}
                    <span>{presetState.profile.review.filter((r) => r.pass).length}/{presetState.profile.review.length} 项通过</span>
                  </div>
                )}
                <section className="workbench-panel">
                  <h3>结构分析</h3>
                  <textarea className="workbench-editor" rows={6} value={presetState.profile.analysis} onChange={(e) => setPresetState({ ...presetState, profile: { ...presetState.profile, analysis: e.target.value } })} placeholder="点击「一键改造预设」自动生成分析与叠加方案。" />
                </section>
                <section className="workbench-panel">
                  <h3>提示词改动（{presetState.profile.promptEdits.length}）</h3>
                  {presetState.profile.promptEdits.length === 0 ? <p className="muted">暂无提示词改动</p> : (
                    <div className="sheet-plan-list">
                      {presetState.profile.promptEdits.map((item, idx) => (
                        <article key={idx}>
                          <strong>{String(item.action ?? 'keep')} · {String(item.identifier ?? '')}</strong>
                          {Boolean(item.reason) && <p>{String(item.reason)}</p>}
                        </article>
                      ))}
                    </div>
                  )}
                </section>
                <section className="workbench-panel">
                  <h3>正则改动（{presetState.profile.regexEdits.length}）</h3>
                  {presetState.profile.regexEdits.length === 0 ? <p className="muted">暂无正则改动</p> : (
                    <div className="sheet-plan-list">
                      {presetState.profile.regexEdits.map((item, idx) => (
                        <article key={idx}>
                          <strong>{String(item.action ?? 'keep')} · #{String(item.index ?? idx)}</strong>
                          {Boolean(item.reason) && <p>{String(item.reason)}</p>}
                        </article>
                      ))}
                    </div>
                  )}
                </section>
              </>
            )}
          </main>
        </div>
      )}
      {targetKind === 'worldbook' && (
        <div className="workbench-body">
          <aside className="workbench-rail">
            <Select
              value={bookName}
              onChange={(val) => {
                setBookName(val);
                setExtDraft(null);
              }}
              ariaLabel="选择世界书"
              options={[
                { value: '__new__', label: '＋ 从外部素材新建世界书' },
                ...worldbooks.map((w) => ({ value: w.name, label: `${w.name}（${w.entries}）` })),
              ]}
            />
            {!isNewBook && bookState && (
              <article className="inventory-card">
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                  <strong>启用改造叠加</strong>
                  <Switch
                    checked={bookState.profile.enabled}
                    onChange={(enabled) => void saveBook({ ...bookState.profile, enabled })}
                  />
                </div>
                <div>{bookState.entriesCount} 条目 · {bookState.constantCount} 常驻</div>
                <small>{bookState.oldTags.length ? `旧标签：${bookState.oldTags.join(' / ')}` : '无旧核心标签残留'}</small>
              </article>
            )}
            {sharedExtraControls}
          </aside>
          <main className="workbench-main">
            {isNewBook ? (
              <ExternalSourcePanel
                kind="worldbook"
                name={extName}
                source={extSource}
                draft={extDraft?.kind === 'worldbook' ? extDraft : null}
                selected={extSelected}
                busy={busy}
                fileRef={extFileRef}
                onNameChange={setExtName}
                onSourceChange={setExtSource}
                onToggleEntry={(idx, checked) => setExtSelected((cur) => cur.map((v, i) => (i === idx ? checked : v)))}
                onPatchEntry={patchExtEntry}
                onImportFile={importExternalFile}
                onGenerate={() => void runExternalCreate()}
                onSave={() => void saveExternalDraft()}
              />
            ) : !bookState ? <div className="empty-state"><h3>暂无独立世界书</h3></div> : (
              <>
                {bookState.profile.review.length > 0 && (
                  <div className={`review-banner ${bookState.profile.review.every((r) => r.pass) ? 'pass' : 'fail'}`}>
                    {bookState.profile.review.every((r) => r.pass) ? <CheckCircle2 size={16} /> : <XCircle size={16} />}
                    <span>{bookState.profile.review.filter((r) => r.pass).length}/{bookState.profile.review.length} 项通过</span>
                  </div>
                )}
                <section className="workbench-panel">
                  <h3>结构分析</h3>
                  <textarea className="workbench-editor" rows={6} value={bookState.profile.analysis} onChange={(e) => setBookState({ ...bookState, profile: { ...bookState.profile, analysis: e.target.value } })} placeholder="点击「一键改造世界书」自动生成分析与叠加方案。" />
                </section>
                <section className="workbench-panel">
                  <h3>条目改动（{bookState.profile.bookEdits.length}）</h3>
                  {bookState.profile.bookEdits.length === 0 ? <p className="muted">暂无条目改动</p> : (
                    <div className="sheet-plan-list">
                      {bookState.profile.bookEdits.map((item, idx) => (
                        <article key={idx}>
                          <strong>{String(item.action ?? 'keep')} · {String(item.comment ?? `#${item.index ?? idx}`)}</strong>
                          {Boolean(item.reason) && <p>{String(item.reason)}</p>}
                        </article>
                      ))}
                    </div>
                  )}
                </section>
              </>
            )}
          </main>
        </div>
      )}
      {targetKind === 'sheet' && (
        <div className="workbench-body">
          {lastError && <div className="workbench-error" role="alert"><XCircle size={15} /><div><strong>表格定制失败</strong><p>{lastError}</p></div><button className="icon-button" onClick={() => setLastError('')}><X size={15} /></button></div>}
          <aside className="workbench-rail">
            <label style={{ display: 'flex', flexDirection: 'column', gap: 4, fontSize: 12 }}>
              <span>基础表格模板</span>
              <Select
                value={sheetName}
                onChange={setSheetName}
                ariaLabel="选择基础表格模板"
                options={[
                  { value: '__new__', label: '＋ 新建定制表格（基于默认）' },
                  ...sheetTemplates.map((s) => ({ value: s.name, label: `${s.name}${s.active ? '（当前）' : ''} · ${s.sheets}表` })),
                ]}
              />
            </label>
            <label style={{ display: 'flex', flexDirection: 'column', gap: 4, fontSize: 12 }}>
              <span>参考角色卡（可选）</span>
              <Select
                value={sheetRefCardId}
                onChange={setSheetRefCardId}
                ariaLabel="参考角色卡"
                options={[
                  { value: '', label: '不引用角色卡' },
                  ...cards.map((c) => ({ value: c.id, label: c.name })),
                ]}
              />
            </label>
            <label style={{ display: 'flex', flexDirection: 'column', gap: 4, fontSize: 12 }}>
              <span>参考世界书（可选）</span>
              <Select
                value={sheetRefBookName}
                onChange={setSheetRefBookName}
                ariaLabel="参考世界书"
                options={[
                  { value: '', label: '不引用世界书' },
                  ...worldbooks.map((w) => ({ value: w.name, label: `${w.name}（${w.entries}条）` })),
                ]}
              />
            </label>
            {sharedExtraControls}
          </aside>
          <main className="workbench-main">
            {!sheetDraft ? (
              <div className="empty-state">
                <h3>表格工作台</h3>
                <p>选择基础表格模板，按需挂接参考角色卡或世界书，点击顶部「一键定制表格」生成专属记录表。</p>
              </div>
            ) : (
              <section className="workbench-panel">
                <header>
                  <div>
                    <h3>定制结果 · {sheetDraft.sheets.length} 张表</h3>
                    <label style={{ display: 'inline-flex', alignItems: 'center', gap: 8, marginTop: 6, fontSize: 13 }}>
                      <span>保存为模板名</span>
                      <input value={sheetSaveName} onChange={(e) => setSheetSaveName(e.target.value)} placeholder="模板名称" />
                    </label>
                  </div>
                </header>
                {sheetDraft.analysis && <pre className="workbench-analysis-box">{sheetDraft.analysis}</pre>}
                <div className="sheet-plan-list">
                  {sheetDraft.sheets.map((s, idx) => (
                    <article key={`${s.name}-${idx}`}>
                      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 }}>
                        <strong>{s.name}</strong>
                        <small className="muted">
                          {s.periodic ? '定期纪要' : '每轮更新'}{s.keyed ? ' · 按行触发' : ''}
                        </small>
                      </div>
                      <pre style={{ fontSize: 12, whiteSpace: 'pre-wrap', margin: '6px 0' }}>{s.ddl}</pre>
                      {s.note && <p style={{ fontSize: 12 }}>{s.note}</p>}
                    </article>
                  ))}
                </div>
              </section>
            )}
          </main>
        </div>
      )}
      <footer>
        <div><Layers3 size={14} /><span>
          {targetKind === 'card' && `${profile?.model || '未运行'} · ${profile?.updatedAt ? new Date(profile.updatedAt).toLocaleString('zh-CN') : '尚未保存'}`}
          {targetKind === 'preset' && `${presetState?.profile.model || '未运行'} · ${presetState?.profile.updatedAt ? new Date(presetState.profile.updatedAt).toLocaleString('zh-CN') : '尚未保存'}`}
          {targetKind === 'worldbook' && `${bookState?.profile.model || '未运行'} · ${bookState?.profile.updatedAt ? new Date(bookState.profile.updatedAt).toLocaleString('zh-CN') : '尚未保存'}`}
          {targetKind === 'sheet' && (sheetDraft ? `已生成 ${sheetDraft.sheets.length} 张表 · 待保存` : '尚未生成定制表格')}
        </span></div>
        {targetKind === 'card' && <button className="primary" {...uia(UIA_IDS.workbench.save, '保存工作台结果')} disabled={Boolean(busy)} onClick={() => void save()}><Save size={15} />{busy === 'save' ? '保存中…' : '保存工作台结果'}</button>}
        {targetKind === 'preset' && <button className="primary" disabled={Boolean(busy) || !presetState} onClick={() => void savePreset()}><Save size={15} />{busy === 'save' ? '保存中…' : '保存预设方案'}</button>}
        {targetKind === 'worldbook' && <button className="primary" disabled={Boolean(busy) || !bookState} onClick={() => void saveBook()}><Save size={15} />{busy === 'save' ? '保存中…' : '保存世界书方案'}</button>}
        {targetKind === 'sheet' && <button className="primary" disabled={Boolean(busy) || !sheetDraft} onClick={() => void saveSheetDraft()}><Save size={15} />{busy === 'sheet_save' ? '保存中…' : '保存并启用表格模板'}</button>}
      </footer>
    </section>
  </div>;
}

function InventoryPanel({ inventory }: { inventory: Inventory | null }) {
  if (!inventory) return <div className="empty-state"><h3>暂无盘点结果</h3><p>点击「一键初始化」，由程序统计角色卡部件与协议标记。</p></div>;
  return <section className="workbench-panel"><header><div><h3>盘点</h3><p className="muted">本地统计（不调用模型）：角色卡规格、部件清单与正则输出标记。</p></div></header>
    <div className="sheet-plan-list">{inventory.facts.map((fact, index) => <article key={index}><p>{fact}</p></article>)}</div>
    {inventory.markers.length > 0 && <p className="muted">协议标记：{inventory.markers.join(' / ')}</p>}
  </section>;
}

function Editor({ title, value, onChange, hint, onRun, busy }: { title: string; value: string; onChange: (value: string) => void; hint?: string; onRun?: () => void; busy?: boolean }) {
  return <section className="workbench-panel"><header><div><h3>{title}</h3>{hint && <p className="muted">{hint}</p>}</div>{onRun && <button className="secondary" disabled={busy} onClick={onRun}>{busy ? <LoaderCircle size={14} className="spin" /> : <Sparkles size={14} />}运行当前步骤</button>}</header><textarea className="workbench-editor" rows={18} value={value} onChange={(event) => onChange(event.target.value)} placeholder="暂无内容，可手动编辑或运行当前步骤由模型生成。" /></section>;
}

function ReadAnalyzePanel({ profile, onChange, onRun, busy }: { profile: CardProfile; onChange: (next: Partial<CardProfile>) => void; onRun: () => void; busy: boolean }) {
  const contract = profile.contract as { goal?: string; keep?: string[]; accept?: string[] };
  const update = (next: Partial<typeof contract>) => onChange({ contract: { ...contract, ...next } });
  return <>
    <Editor title="结构分析" value={profile.analysis} onChange={(value) => onChange({ analysis: value })} hint="精读卡片后整合成的结构分析，作为后续改造的共同背景。" onRun={onRun} busy={busy} />
    <section className="workbench-panel"><h3>写作契约</h3><label>目标<input value={contract.goal ?? ''} onChange={(event) => update({ goal: event.target.value })} /></label>
      <label>不可改变<textarea rows={5} value={(contract.keep ?? []).join('\n')} onChange={(event) => update({ keep: event.target.value.split('\n').filter(Boolean) })} /></label>
      <div><span className="eyebrow">验收项（固定项 + 模型追加项，只读）</span>
        <ul className="verify-list">
          {FIXED_ACCEPT_TITLES.map((title) => <article key={title} className="pass"><CheckCircle2 size={15} /><span><strong>{title}</strong><small>程序固定项</small></span></article>)}
          {profile.acceptAdded.map((item) => <article key={item} className="pass"><CheckCircle2 size={15} /><span><strong>{item}</strong><small>模型追加项</small></span></article>)}
          {profile.acceptRejected.map((item) => <article key={item.item} className="fail"><XCircle size={15} /><span><strong>{item.item}</strong><small>被拒：{item.reason}</small></span></article>)}
        </ul>
      </div>
    </section>
  </>;
}

function GuideEditor({ profile, onChange }: { profile: CardProfile; onChange: (next: Partial<CardProfile>) => void }) {
  const guide = profile.guidance;
  const set = (key: keyof typeof guide, value: string) => onChange({ guidance: { ...guide, [key]: value } });
  return <section className="workbench-panel"><header><div><h3>阶段要求</h3><p className="muted">分别注入构思、正文与填表阶段的系统提示词。</p></div></header>
    {([
      ['plan', '构思阶段'], ['write', '正文阶段'], ['update', '填表阶段'],
    ] as const).map(([key, label]) => <label key={key}>{label}<textarea rows={5} value={guide[key]} onChange={(event) => set(key, event.target.value)} /></label>)}
  </section>;
}

function SheetPlan({ profile, onChange }: { profile: CardProfile; onChange: (next: Partial<CardProfile>) => void }) {
  return <section className="workbench-panel"><header><div><h3>记录表方案</h3><p className="muted">当前角色卡数据表方案（不替换全局模板）</p></div></header>
    {profile?.sheets?.length ? <div className="sheet-plan-list">{profile.sheets.map((sheet) => <article key={sheet.name}><strong>{sheet.name}</strong><p>{sheet.note}</p><pre>{sheet.ddl}</pre></article>)}</div> : <div className="empty-state"><h3>暂无记录表方案</h3><p>运行当前步骤由模型为当前角色卡设计 TavernDB 表；保存后可用于填表。</p></div>}
    {profile?.sheets?.length ? <div className="section-actions"><button className="secondary" onClick={() => onChange({ sheets: null })}>清空方案，沿用全局表格</button></div> : null}
  </section>;
}

function SheetsGuidePanel({ profile, onChange, onRun, busy }: { profile: CardProfile; onChange: (next: Partial<CardProfile>) => void; onRun: () => void; busy: boolean }) {
  return <>
    <SheetPlan profile={profile} onChange={onChange} />
    <GuideEditor profile={profile} onChange={onChange} />
    <div className="section-actions"><button className="secondary" disabled={busy} onClick={onRun}>{busy ? <LoaderCircle size={14} className="spin" /> : <BookOpen size={14} />}重新生成记录表与阶段要求</button></div>
  </>;
}

function BookPanel({ profile, onRun, busy }: { profile: CardProfile | null; onRun: () => void; busy: boolean }) {
  const entries = Array.isArray(profile?.book) ? (profile!.book as unknown[]) : [];
  return <section className="workbench-panel"><header><div><h3>世界书改动</h3><p className="muted">条目改写、停用、新增与关键词调整（无变更时为空数组）。</p></div><button className="secondary" disabled={busy} onClick={onRun}>{busy ? <LoaderCircle size={14} className="spin" /> : <BookOpen size={14} />}重新检查世界书</button></header>
    {entries.length ? <div className="sheet-plan-list">{entries.map((entry, index) => <article key={index}><pre>{JSON.stringify(entry, null, 2)}</pre></article>)}</div> : <div className="empty-state"><h3>暂无世界书变更</h3><p>运行当前步骤由模型检查世界书；无需调整时输出空数组。</p></div>}
  </section>;
}

function RegexOpeningPanel({ profile, onRun, busy }: { profile: CardProfile | null; onRun: () => void; busy: boolean }) {
  const regexEntries = Array.isArray(profile?.regex) ? (profile!.regex as unknown[]) : [];
  const openings = Object.entries(profile?.openings ?? {});
  return <>
    <section className="workbench-panel"><header><div><h3>正则适配</h3><p className="muted">不修改聊天预设；兼容旧标签的正则需同时匹配新旧格式。</p></div><button className="secondary" disabled={busy} onClick={onRun}>{busy ? <LoaderCircle size={14} className="spin" /> : <FileJson size={14} />}重新生成正则与开场白</button></header>
      {regexEntries.length ? <div className="sheet-plan-list">{regexEntries.map((entry, index) => <article key={index}><pre>{JSON.stringify(entry, null, 2)}</pre></article>)}</div> : <p className="muted">沿用原卡正则。</p>}
    </section>
    <section className="workbench-panel"><h3>开场白统一</h3><p className="muted">保留原有剧情事实，将变量、状态栏与选项收拢至统一标签；保存后新建对话将使用改写结果。</p>
      <div className="opening-preview">{openings.map(([id, text]) => <article key={id}><strong>{id === 'primary' ? '主开场' : id}</strong><p>{text.slice(0, 300)}</p></article>)}{openings.length === 0 && <p className="muted">暂无改写内容</p>}</div>
    </section>
  </>;
}

function TrialResultCard({ result }: { result: WorkbenchTrialResult }) {
  return (
    <div className="workbench-analysis-box" style={{ marginTop: 10 }}>
      <div className="workbench-audit-strip" style={{ marginBottom: 6 }}>
        {result.checks.map((c) => (
          <span key={c.id} className={`audit-pill ${c.pass ? 'pass' : 'warn'}`}>
            {c.pass ? <CheckCircle2 size={12} /> : <XCircle size={12} />}
            {c.label}
          </span>
        ))}
        <span className="audit-pill">{(result.elapsedMs / 1000).toFixed(1)}s</span>
      </div>
      <div style={{ color: 'var(--text)', lineHeight: 1.65 }}>{result.reply}</div>
    </div>
  );
}

function VerifyList({ profile, onRun, onTrial, trialResult, busy, trialBusy }: { profile: CardProfile | null; onRun: () => void; onTrial: () => void; trialResult: WorkbenchTrialResult | null; busy: boolean; trialBusy: boolean }) {
  const grouped = groupReviewItems(profile?.review ?? []);
  const renderRow = (item: { item: string; pass: boolean; note: string }) => (
    <article key={`${item.item}-${item.note}`} className={item.pass ? 'pass' : 'fail'}>
      {item.pass ? <CheckCircle2 size={15} /> : <XCircle size={15} />}
      <span><strong>{item.item}</strong>{item.note && <small>{item.note}</small>}</span>
    </article>
  );
  return <section className="workbench-panel"><header><div><h3>验收修正</h3></div><div style={{ display: 'flex', gap: 6 }}><button className="secondary" disabled={busy || trialBusy} onClick={onTrial}>{trialBusy ? <LoaderCircle size={14} className="spin" /> : <Sparkles size={14} />}试跑 1 轮</button><button className="secondary" disabled={busy || trialBusy} onClick={onRun}>{busy ? <LoaderCircle size={14} className="spin" /> : <CheckCircle2 size={14} />}重新验收</button></div></header>
    {trialResult && <TrialResultCard result={trialResult} />}
    {profile?.review.length ? <>
      <h4>程序固定项（{grouped.fixed.length}）</h4>
      <div className="verify-list">{grouped.fixed.map(renderRow)}</div>
      <h4>模型追加项（{grouped.added.length}）</h4>
      <div className="verify-list">{grouped.added.length ? grouped.added.map(renderRow) : <p className="muted">暂无追加验收项。</p>}</div>
      <h4>被拒项（{grouped.rejected.length}）</h4>
      <div className="verify-list">{grouped.rejected.length ? grouped.rejected.map(renderRow) : <p className="muted">暂无被拒项。</p>}</div>
    </> : <div className="empty-state"><h3>暂无验收结果</h3><p>先完成读卡分析、记录表与阶段要求，再运行验收修正。</p></div>}
  </section>;
}

function ExternalSourcePanel({
  kind, name, source, draft, selected, trialResult, busy, fileRef,
  onNameChange, onSourceChange, onToggleEntry, onPatchEntry, onImportFile, onGenerate, onTrial, onSave,
}: {
  kind: 'worldbook' | 'card';
  name: string;
  source: string;
  draft: WorkbenchExternalDraft | null;
  selected: boolean[];
  trialResult?: WorkbenchTrialResult | null;
  busy: string;
  fileRef: React.RefObject<HTMLInputElement | null>;
  onNameChange: (v: string) => void;
  onSourceChange: (v: string) => void;
  onToggleEntry: (index: number, checked: boolean) => void;
  onPatchEntry: (index: number, patch: Partial<WorkbenchExternalDraft['entries'][number]>) => void;
  onImportFile: (e: ChangeEvent<HTMLInputElement>) => void;
  onGenerate: () => void;
  onTrial?: () => void;
  onSave: () => void;
}) {
  const [editingIdx, setEditingIdx] = useState<number | null>(null);
  const isCard = kind === 'card';
  const cardData = (draft?.cardRaw as { data?: Record<string, unknown> } | null | undefined)?.data;
  const adoptedEntries = draft ? draft.entries.filter((_, idx) => selected[idx] !== false) : [];
  const audits = draft
    ? (isCard ? auditExternalCard(draft.cardRaw, adoptedEntries) : auditExternalWorldbook(adoptedEntries))
    : [];
  return (
    <>
      <input
        ref={fileRef}
        type="file"
        accept=".txt,.md,.json,text/plain,text/markdown,application/json"
        style={{ display: 'none' }}
        onChange={onImportFile}
      />
      <section className="workbench-panel">
        <header>
          <h3>从外部素材新建{isCard ? '角色卡' : '世界书'}</h3>
          <button type="button" className="secondary" disabled={Boolean(busy)} onClick={() => fileRef.current?.click()}>
            <Upload size={14} />导入文件
          </button>
        </header>
        <div className="form-grid" style={{ gap: 10 }}>
          <label>
            名称
            <input
              value={name}
              onChange={(e) => onNameChange(e.target.value)}
              placeholder={isCard ? '输入角色卡名称' : '输入世界书名称'}
            />
          </label>
          <label>
            粘贴素材
            <textarea
              className="workbench-editor"
              rows={7}
              value={source}
              onChange={(e) => onSourceChange(e.target.value)}
              placeholder="粘贴素材，或点击右上角导入文件"
            />
          </label>
        </div>
        <div className="section-actions" style={{ marginTop: 10 }}>
          <button type="button" className="primary" disabled={Boolean(busy) || !name.trim()} onClick={onGenerate}>
            {busy === 'external_create' ? <LoaderCircle size={14} className="spin" /> : <Sparkles size={14} />}
            生成预览
          </button>
        </div>
      </section>
      {draft && (
        <section className="workbench-panel">
          <header>
            <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
              <h3>生成预览：{draft.name}</h3>
              {draft.webUsed && <span className="pill">已联网</span>}
              {draft.usedSkills && draft.usedSkills.length > 0 && (
                <span className="pill">Skill: {draft.usedSkills.join(', ')}</span>
              )}
            </div>
            <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
              {isCard && onTrial && (
                <button type="button" className="secondary" disabled={Boolean(busy)} onClick={onTrial}>
                  {busy === 'trial' ? <LoaderCircle size={14} className="spin" /> : <Sparkles size={14} />}
                  试跑 1 轮
                </button>
              )}
              <button type="button" className="primary" disabled={Boolean(busy) || (!isCard && adoptedEntries.length === 0)} onClick={onSave}>
                {busy === 'external_save' ? <LoaderCircle size={14} className="spin" /> : <Save size={14} />}
                保存{draft.entries.length > 0 ? `（${adoptedEntries.length}/${draft.entries.length} 条）` : ''}
              </button>
            </div>
          </header>
          {isCard && trialResult && <TrialResultCard result={trialResult} />}
          {audits.length > 0 && (
            <div className="workbench-audit-strip" aria-label="程序自动体检">
              {audits.map((item) => (
                <span key={item.id} className={`audit-pill ${item.status}`} title={item.detail ?? item.label}>
                  {item.status === 'pass' ? <CheckCircle2 size={12} /> : <XCircle size={12} />}
                  {item.label}
                </span>
              ))}
            </div>
          )}
          {draft.analysis && <pre className="workbench-analysis-box">{draft.analysis}</pre>}
          {isCard && cardData && (
            <div className="sheet-plan-list" style={{ marginBottom: 10 }}>
              <article>
                <strong>{String(cardData.name ?? draft.name)}</strong>
                {Boolean(cardData.description) && <p>{String(cardData.description)}</p>}
                {Boolean(cardData.first_mes) && <small>开场白：{String(cardData.first_mes).slice(0, 140)}</small>}
              </article>
            </div>
          )}
          {draft.entries.length > 0 && (
            <div className="sheet-plan-list">
              {draft.entries.map((entry, idx) => {
                const kept = selected[idx] !== false;
                const isEditing = editingIdx === idx;
                return (
                  <article key={`${entry.id ?? idx}-${entry.comment}`} style={kept ? undefined : { opacity: 0.48 }}>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                      <Switch label={`采纳 ${entry.comment}`} checked={kept} onChange={(checked) => onToggleEntry(idx, checked)} />
                      <StatusLight iconOnly light={entry.constant ? 'blue' : 'green'} />
                      <strong style={{ flex: 1, minWidth: 0, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{entry.comment}</strong>
                      <button type="button" className="text-button" onClick={() => setEditingIdx(isEditing ? null : idx)}>
                        {isEditing ? '收起' : '微调'}
                      </button>
                    </div>
                    <small className="muted" style={{ display: 'block', marginTop: 4 }}>
                      {entry.constant
                        ? '常驻'
                        : `${entry.keys.join(', ') || '无主关键词'}${entry.selective && entry.secondaryKeys.length ? ` ＋ 次词：${entry.secondaryKeys.join(', ')}` : ''}`}
                    </small>
                    {isEditing ? (
                      <div className="form-grid" style={{ gap: 6, marginTop: 8 }}>
                        {!entry.constant && (
                          <label>
                            主关键词
                            <input value={entry.keys.join(', ')} onChange={(e) => onPatchEntry(idx, { keys: splitKeys(e.target.value) })} />
                          </label>
                        )}
                        {!entry.constant && (
                          <label>
                            次关键词（逗号分隔，填后自动启用防误触）
                            <input
                              value={entry.secondaryKeys.join(', ')}
                              onChange={(e) => {
                                const nextSec = splitKeys(e.target.value);
                                onPatchEntry(idx, { secondaryKeys: nextSec, selective: nextSec.length > 0 });
                              }}
                            />
                          </label>
                        )}
                        <label>
                          条目正文
                          <textarea rows={3} value={entry.content} onChange={(e) => onPatchEntry(idx, { content: e.target.value })} />
                        </label>
                      </div>
                    ) : (
                      <p style={{ marginTop: 4 }}>{entry.content}</p>
                    )}
                  </article>
                );
              })}
            </div>
          )}
        </section>
      )}
    </>
  );
}
