import { useEffect, useMemo, useRef, useState, type ChangeEvent } from 'react';
import { CheckCircle2, Layers3, LoaderCircle, RotateCcw, RefreshCw, Save, Sparkles, X, XCircle } from './icons';
import { Segmented } from './Segmented';
import { Select } from './Select';
import { api } from '../lib/api';
import { useEscapeKey } from '../lib/backStack';
import type {
  CardProfile, CardSummary, Inventory, ModelProfile, PresetListEntry, PresetWorkbenchState,
  SheetListEntry, SheetWorkbenchDraft, StepStatus, WorkbenchExternalDraft, WorkbenchResult, WorkbenchTrialResult, WorldbookSummary, WorldbookWorkbenchState,
} from '../types';
import { failureSummary, hasResumePoint, pendingSteps, stepStatusMap, WORKBENCH_STEPS } from '../lib/workbench';
import { uia, UIA_IDS } from '../lib/uia';
import { BookPanel, InventoryPanel, ReadAnalyzePanel, RegexOpeningPanel, SheetsGuidePanel, VerifyList } from './workbench/CardStepPanels';
import { ExternalSourcePanel } from './workbench/ExternalSourcePanel';
import { PresetWorkbenchBody, SheetWorkbenchBody, WorkbenchSharedControls, WorldbookWorkbenchBody } from './workbench/WorkbenchAssetPanels';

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
    prompt: '遵循 Parink 工作台内置规范：先立目标/红线/验收，严守原素材事实与零抢话底线，按任务按需调用 read_skill 查阅对应专项规范并执行无损改造。',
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
  // 覆盖层要能被 Esc 关掉；弹层叠在聊天之上时，Esc 只关最上层。
  useEscapeKey(open, onClose);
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
    <WorkbenchSharedControls
      wbPresetId={wbPresetId}
      onWbPresetChange={setWbPresetId}
      allWbPresets={allWbPresets}
      activeWbPreset={activeWbPreset}
      onDeleteCustomWbPreset={deleteCustomWbPreset}
      webSearch={webSearch}
      onWebSearchChange={setWebSearch}
      request={request}
      onRequestChange={setRequest}
      newWbPresetName={newWbPresetName}
      onNewWbPresetNameChange={setNewWbPresetName}
      onSaveCustomWbPreset={saveCustomWbPreset}
    />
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
        <PresetWorkbenchBody
          presetName={presetName}
          onPresetNameChange={setPresetName}
          presets={presets}
          presetState={presetState}
          onSavePreset={(nextProfile) => void savePreset(nextProfile)}
          onChangePresetState={setPresetState}
          sharedExtraControls={sharedExtraControls}
        />
      )}
      {targetKind === 'worldbook' && (
        <WorldbookWorkbenchBody
          bookName={bookName}
          onSelectBook={(val) => {
            setBookName(val);
            setExtDraft(null);
          }}
          worldbooks={worldbooks}
          isNewBook={isNewBook}
          bookState={bookState}
          onSaveBook={(nextProfile) => void saveBook(nextProfile)}
          onChangeBookState={setBookState}
          sharedExtraControls={sharedExtraControls}
          extName={extName}
          extSource={extSource}
          extDraft={extDraft?.kind === 'worldbook' ? extDraft : null}
          extSelected={extSelected}
          busy={busy}
          extFileRef={extFileRef}
          onExtNameChange={setExtName}
          onExtSourceChange={setExtSource}
          onToggleEntry={(idx, checked) => setExtSelected((cur) => cur.map((v, i) => (i === idx ? checked : v)))}
          onPatchEntry={patchExtEntry}
          onImportFile={importExternalFile}
          onGenerateExternal={() => void runExternalCreate()}
          onSaveExternal={() => void saveExternalDraft()}
        />
      )}
      {targetKind === 'sheet' && (
        <SheetWorkbenchBody
          lastError={lastError}
          onClearError={() => setLastError('')}
          sheetName={sheetName}
          onSheetNameChange={setSheetName}
          sheetTemplates={sheetTemplates}
          sheetRefCardId={sheetRefCardId}
          onSheetRefCardChange={setSheetRefCardId}
          cards={cards}
          sheetRefBookName={sheetRefBookName}
          onSheetRefBookChange={setSheetRefBookName}
          worldbooks={worldbooks}
          sharedExtraControls={sharedExtraControls}
          sheetDraft={sheetDraft}
          sheetSaveName={sheetSaveName}
          onSheetSaveNameChange={setSheetSaveName}
        />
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
