import { useCallback, useEffect, useState } from 'react';
import {
  Activity, ChevronLeft, ChevronRight, KeyRound, Palette, Plus, RefreshCw, Save, Search, Trash2, Volume2,
} from './icons';
import { api } from '../lib/api';
import { IMAGE_APIS, imageApiFromString, imageApiOf, type ImageApi } from '../lib/imageBackend';
import type { ModelProfile } from '../types';
import { Chips } from './Chips';
import { useConfirm } from './ConfirmDialog';
import { Select } from './Select';
import { SliderField } from './SliderField';

export type MediaService = {
  id: string;
  name: string;
  endpoint: string;
  model: string;
  size?: string;
  style?: string;
  voice?: string;
  vendor?: string;
  api?: string;
  workflow?: string;
  negative?: string;
  steps?: number;
  cfg?: number;
  sampler?: string;
};

const CONTEXT_CHIPS = [
  { value: '0', label: '不限' },
  { value: '8192', label: '8K' },
  { value: '16384', label: '16K' },
  { value: '32768', label: '32K' },
  { value: '65536', label: '64K' },
  { value: '128000', label: '128K' },
  { value: '200000', label: '200K' },
];

const emptyProfile: ModelProfile = {
  id: '',
  name: '',
  kind: 'openai',
  endpoint: 'https://api.openai.com/v1',
  model: '',
  temperature: 0.8,
  maxTokens: 16384,
  updatedAt: 0,
  serviceId: '',
  serviceName: '',
  size: '1024x1024',
  style: '',
  voice: '',
  reasoning: 'low',
  contextSize: 0,
};

const endpoints: Record<string, string> = {
  openai: 'https://api.openai.com/v1',
  responses: 'https://api.openai.com/v1',
  claude: 'https://api.anthropic.com/v1',
  gemini: 'https://generativelanguage.googleapis.com/v1beta',
  embedding: 'https://api.openai.com/v1',
  rerank: 'https://api.openai.com/v1',
};

const IMAGE_MODEL_PRESETS: Record<ImageApi, string[]> = {
  openai: ['gpt-image-1', 'dall-e-3'],
  novelai: ['nai-diffusion-4-5-full', 'nai-diffusion-4-5-curated', 'nai-diffusion-4-full', 'nai-diffusion-3'],
  gemini: ['gemini-2.5-flash-image', 'imagen-3.0-generate-002'],
  sd_webui: ['sd_xl_base_1.0'],
  comfyui: ['sd_xl_base_1.0.safetensors'],
};

function parseMedia(text: string | undefined): MediaService[] {
  try {
    const value = JSON.parse(text || '[]');
    return Array.isArray(value)
      ? value.filter((item) => item && typeof item === 'object' && typeof item.id === 'string')
      : [];
  } catch {
    return [];
  }
}

function newMedia(kind: 'image' | 'tts'): MediaService {
  const id = `${kind}-${Date.now().toString(36)}`;
  return kind === 'image'
    ? { id, name: '新图片服务', api: 'novelai', endpoint: 'https://image.novelai.net', model: 'nai-diffusion-4-5-full', size: '1024x1024', style: '' }
    : { id, name: '新语音服务', endpoint: 'https://api.openai.com/v1', model: 'gpt-4o-mini-tts', voice: 'alloy', vendor: 'openai' };
}

type FilterKind = 'all' | 'text' | 'image' | 'tts';
type WizardCategory = 'text' | 'image' | 'tts' | 'retrieval';

interface Props {
  initialKind?: 'text' | 'image' | 'tts';
  profiles: ModelProfile[];
  settings: Record<string, string>;
  saveSetting: (key: string, value: string | null) => Promise<void>;
  notify: (message: string) => void;
  onSaved: (profile: ModelProfile) => void;
  onProfilesChanged: () => void;
}

/**
 * 模型配置页：
 * 1. 默认展示所有已配置模型的总览列表，右上角「+ 添加模型」（空态时居中提供添加按钮）；
 * 2. 点击「+ 添加模型」进入分步向导：第 1 步选类型（文本 / 生图 / 语音 / 向量重排）→ 第 2 步填资料并保存；
 * 3. 点击列表中的任意模型进入独立编辑页，随时可返回列表。
 */
export function ModelsPanel({ initialKind, profiles, settings, saveSetting, notify, onSaved, onProfilesChanged }: Props) {
  const confirm = useConfirm();
  const [filter, setFilter] = useState<FilterKind>(initialKind && initialKind !== 'text' ? initialKind : 'all');
  const [view, setView] = useState<'list' | 'wizard-type' | 'edit-text' | 'edit-media'>('list');
  const [wizardMode, setWizardMode] = useState(false);

  // 文本 / 向量模型编辑态
  const [profile, setProfile] = useState<ModelProfile>(emptyProfile);
  const [apiKey, setApiKey] = useState('');
  const [showKey, setShowKey] = useState(false);
  const [keyPresent, setKeyPresent] = useState<boolean | null>(null);
  const [availableModels, setAvailableModels] = useState<string[]>([]);
  const [fetchingModels, setFetchingModels] = useState(false);
  const [saving, setSaving] = useState(false);
  const [testing, setTesting] = useState(false);
  const [testResult, setTestResult] = useState('');

  // 生图 / 语音服务列表与编辑态
  const [imageServices, setImageServices] = useState<MediaService[]>(() => parseMedia(settings.image_services));
  const [ttsServices, setTtsServices] = useState<MediaService[]>(() => parseMedia(settings.tts_services));
  const [mediaKind, setMediaKind] = useState<'image' | 'tts'>('image');
  const [editingMedia, setEditingMedia] = useState<MediaService | null>(null);
  const [mediaKeyInput, setMediaKeyInput] = useState('');
  const [mediaKeyState, setMediaKeyState] = useState<Record<string, boolean>>({});
  const [testingMedia, setTestingMedia] = useState(false);
  const [mediaNotice, setMediaNotice] = useState('');

  useEffect(() => {
    setImageServices(parseMedia(settings.image_services));
    setTtsServices(parseMedia(settings.tts_services));
  }, [settings.image_services, settings.tts_services]);

  const refreshMediaKey = useCallback(async (kind: 'image' | 'tts', id: string) => {
    if (!id) return;
    try {
      const present = await api.mediaKeyPresent(kind, id);
      setMediaKeyState((state) => ({ ...state, [`${kind}:${id}`]: present }));
    } catch {
      setMediaKeyState((state) => ({ ...state, [`${kind}:${id}`]: false }));
    }
  }, []);

  useEffect(() => {
    for (const s of parseMedia(settings.image_services)) void refreshMediaKey('image', s.id);
    for (const s of parseMedia(settings.tts_services)) void refreshMediaKey('tts', s.id);
  }, [settings.image_services, settings.tts_services, refreshMediaKey]);

  const refreshKeyState = useCallback(async (id: string) => {
    if (!id) { setKeyPresent(null); return; }
    try { setKeyPresent(await api.profileKeyPresent(id)); } catch { setKeyPresent(null); }
  }, []);

  useEffect(() => {
    if (view === 'edit-text') void refreshKeyState(profile.id);
  }, [view, profile.id, refreshKeyState]);

  const openWizard = () => {
    setWizardMode(true);
    setView('wizard-type');
    setTestResult('');
    setMediaNotice('');
  };

  const pickWizardCategory = (cat: WizardCategory) => {
    setWizardMode(true);
    setTestResult('');
    setMediaNotice('');
    if (cat === 'text') {
      setProfile({ ...emptyProfile, kind: 'openai', endpoint: endpoints.openai });
      setApiKey('');
      setAvailableModels([]);
      setView('edit-text');
    } else if (cat === 'retrieval') {
      setProfile({ ...emptyProfile, kind: 'embedding', endpoint: endpoints.embedding });
      setApiKey('');
      setAvailableModels([]);
      setView('edit-text');
    } else if (cat === 'image') {
      setMediaKind('image');
      setEditingMedia(newMedia('image'));
      setMediaKeyInput('');
      setView('edit-media');
    } else {
      setMediaKind('tts');
      setEditingMedia(newMedia('tts'));
      setMediaKeyInput('');
      setView('edit-media');
    }
  };

  const openEditProfile = (item: ModelProfile) => {
    setWizardMode(false);
    setProfile(item);
    setApiKey('');
    setAvailableModels([]);
    setTestResult('');
    setView('edit-text');
  };

  const openEditMedia = (kind: 'image' | 'tts', svc: MediaService) => {
    setWizardMode(false);
    setMediaKind(kind);
    setEditingMedia({ ...svc });
    setMediaKeyInput('');
    setMediaNotice('');
    setView('edit-media');
  };

  const updateProfile = <K extends keyof ModelProfile>(key: K, value: ModelProfile[K]) => {
    setProfile((curr) => ({ ...curr, [key]: value }));
  };

  const saveTextModel = async () => {
    setSaving(true);
    setTestResult('');
    try {
      const normalized: ModelProfile = {
        ...profile,
        name: profile.name.trim() || profile.model.trim() || '未命名模型',
      };
      const saved = await api.saveProfile(normalized, apiKey || undefined);
      onSaved(saved);
      setApiKey('');
      setView('list');
    } catch (reason) {
      setTestResult(`保存失败：${String(reason)}`);
    } finally {
      setSaving(false);
    }
  };

  const deleteTextModel = async () => {
    if (!profile.id) return;
    const confirmed = await confirm({
      title: '删除模型',
      message: `删除模型「${profile.name}」？`,
      confirmLabel: '确认删除',
      tone: 'danger',
    });
    if (!confirmed) return;
    try {
      await api.deleteProfile(profile.id);
      onProfilesChanged();
      notify('模型已删除');
      setView('list');
    } catch (reason) {
      notify(`删除失败：${String(reason)}`);
    }
  };

  const saveMediaModel = async () => {
    if (!editingMedia) return;
    setSaving(true);
    setMediaNotice('');
    try {
      const list = mediaKind === 'image' ? imageServices : ttsServices;
      const exists = list.some((item) => item.id === editingMedia.id);
      const nextList = exists
        ? list.map((item) => (item.id === editingMedia.id ? editingMedia : item))
        : [...list, editingMedia];
      if (mediaKind === 'image') setImageServices(nextList);
      else setTtsServices(nextList);
      await saveSetting(mediaKind === 'image' ? 'image_services' : 'tts_services', JSON.stringify(nextList));
      if (mediaKeyInput.trim()) {
        if (mediaKind === 'image') await api.saveImageServiceKey(editingMedia.id, mediaKeyInput.trim());
        else await api.saveTtsServiceKey(editingMedia.id, mediaKeyInput.trim());
        await refreshMediaKey(mediaKind, editingMedia.id);
      }
      notify(mediaKind === 'image' ? '生图服务已保存' : '语音服务已保存');
      setView('list');
    } catch (reason) {
      setMediaNotice(`保存失败：${String(reason)}`);
    } finally {
      setSaving(false);
    }
  };

  const deleteMediaModel = async () => {
    if (!editingMedia) return;
    const confirmed = await confirm({
      title: mediaKind === 'image' ? '删除生图服务' : '删除语音服务',
      message: `删除「${editingMedia.name || editingMedia.model}」？`,
      confirmLabel: '确认删除',
      tone: 'danger',
    });
    if (!confirmed) return;
    const list = mediaKind === 'image' ? imageServices : ttsServices;
    const nextList = list.filter((item) => item.id !== editingMedia.id);
    if (mediaKind === 'image') setImageServices(nextList);
    else setTtsServices(nextList);
    await saveSetting(mediaKind === 'image' ? 'image_services' : 'tts_services', JSON.stringify(nextList));
    notify('服务已删除');
    setView('list');
  };

  const testCurrentMedia = async () => {
    if (!editingMedia) return;
    setTestingMedia(true);
    setMediaNotice('正在测试连接…');
    try {
      const list = mediaKind === 'image' ? imageServices : ttsServices;
      const exists = list.some((item) => item.id === editingMedia.id);
      const nextList = exists
        ? list.map((item) => (item.id === editingMedia.id ? editingMedia : item))
        : [...list, editingMedia];
      await saveSetting(mediaKind === 'image' ? 'image_services' : 'tts_services', JSON.stringify(nextList));
      if (mediaKeyInput.trim()) {
        if (mediaKind === 'image') await api.saveImageServiceKey(editingMedia.id, mediaKeyInput.trim());
        else await api.saveTtsServiceKey(editingMedia.id, mediaKeyInput.trim());
      }
      const msg = await api.testMediaService(mediaKind, editingMedia.id);
      setMediaNotice(msg);
      notify(msg);
    } catch (reason) {
      const err = `测试失败：${String(reason)}`;
      setMediaNotice(err);
    } finally {
      setTestingMedia(false);
    }
  };

  // ---- 视图 1：模型总览列表 ----
  if (view === 'list') {
    const showText = filter === 'all' || filter === 'text';
    const showImage = filter === 'all' || filter === 'image';
    const showTts = filter === 'all' || filter === 'tts';
    const visibleText = showText ? profiles : [];
    const visibleImage = showImage ? imageServices : [];
    const visibleTts = showTts ? ttsServices : [];
    const totalVisible = visibleText.length + visibleImage.length + visibleTts.length;
    const totalAll = profiles.length + imageServices.length + ttsServices.length;

    return (
      <section className="settings-section models-list-section">
        <div className="models-list-topbar">
          <div className="settings-kind-tabs" style={{ margin: 0, borderBottom: 0 }}>
            <button type="button" className={filter === 'all' ? 'active' : ''} onClick={() => setFilter('all')}>全部（{totalAll}）</button>
            <button type="button" className={filter === 'text' ? 'active' : ''} onClick={() => setFilter('text')}>文本（{profiles.length}）</button>
            <button type="button" className={filter === 'image' ? 'active' : ''} onClick={() => setFilter('image')}>生图（{imageServices.length}）</button>
            <button type="button" className={filter === 'tts' ? 'active' : ''} onClick={() => setFilter('tts')}>语音（{ttsServices.length}）</button>
          </div>
          <button type="button" className="primary" onClick={openWizard}>
            <Plus size={15} />添加模型
          </button>
        </div>

        {totalVisible === 0 ? (
          <div className="empty-state" style={{ marginTop: 12 }}>
            <KeyRound size={32} />
            <h3>{totalAll === 0 ? '尚未配置任何模型' : '当前分类暂无模型'}</h3>
            <button type="button" className="primary" style={{ marginTop: 10 }} onClick={openWizard}>
              <Plus size={15} />添加模型
            </button>
          </div>
        ) : (
          <div className="model-overview-list">
            {visibleText.map((item) => {
              const isRetrieval = item.kind === 'embedding' || item.kind === 'rerank';
              return (
                <button key={`t:${item.id}`} type="button" className="model-overview-card" onClick={() => openEditProfile(item)}>
                  <div className="model-overview-main">
                    <div className="model-overview-title">
                      <span className="pill">{isRetrieval ? (item.kind === 'embedding' ? '向量' : '重排') : '文本'}</span>
                      <strong>{item.name || item.model}</strong>
                    </div>
                    <small className="mono">{[item.serviceName, item.model || item.kind].filter(Boolean).join(' · ')}</small>
                  </div>
                  <ChevronRight size={16} className="muted" />
                </button>
              );
            })}
            {visibleImage.map((svc) => {
              const svcApi = imageApiFromString(svc.api) ?? imageApiOf(svc);
              const svcInfo = IMAGE_APIS.find((i) => i.id === svcApi) ?? IMAGE_APIS[0];
              return (
                <button key={`i:${svc.id}`} type="button" className="model-overview-card" onClick={() => openEditMedia('image', svc)}>
                  <div className="model-overview-main">
                    <div className="model-overview-title">
                      <span className="pill">生图</span>
                      <strong>{svc.name || svcInfo.label}</strong>
                    </div>
                    <small className="mono">{svcInfo.label} · {svc.model || svcInfo.defaultModel}</small>
                  </div>
                  <ChevronRight size={16} className="muted" />
                </button>
              );
            })}
            {visibleTts.map((svc) => (
              <button key={`s:${svc.id}`} type="button" className="model-overview-card" onClick={() => openEditMedia('tts', svc)}>
                <div className="model-overview-main">
                  <div className="model-overview-title">
                    <span className="pill">语音</span>
                    <strong>{svc.name || '语音服务'}</strong>
                  </div>
                  <small className="mono">{svc.model || 'tts'} · {svc.voice || '默认音色'}</small>
                </div>
                <ChevronRight size={16} className="muted" />
              </button>
            ))}
          </div>
        )}
      </section>
    );
  }

  // ---- 视图 2：添加向导 Step 1（选择模型类型） ----
  if (view === 'wizard-type') {
    return (
      <section className="settings-section models-wizard-section">
        <div className="models-subbar">
          <button type="button" className="secondary" onClick={() => setView('list')}>
            <ChevronLeft size={15} />返回模型列表
          </button>
          <span className="muted small">第 1 步 / 共 2 步 · 选择模型类型</span>
        </div>
        <div className="wizard-type-grid">
          <button type="button" className="wizard-type-card" onClick={() => pickWizardCategory('text')}>
            <KeyRound size={22} />
            <strong>文本对话模型</strong>
            <small>OpenAI 兼容 / Claude / Gemini / DeepSeek</small>
          </button>
          <button type="button" className="wizard-type-card" onClick={() => pickWizardCategory('image')}>
            <Palette size={22} />
            <strong>生图服务</strong>
            <small>NovelAI / OpenAI / Gemini / SD / ComfyUI</small>
          </button>
          <button type="button" className="wizard-type-card" onClick={() => pickWizardCategory('tts')}>
            <Volume2 size={22} />
            <strong>语音服务（TTS）</strong>
            <small>OpenAI / ElevenLabs / 兼容语音接口</small>
          </button>
          <button type="button" className="wizard-type-card" onClick={() => pickWizardCategory('retrieval')}>
            <Search size={22} />
            <strong>向量 / 重排模型</strong>
            <small>Embedding 与 Rerank 检索增强</small>
          </button>
        </div>
      </section>
    );
  }

  // ---- 视图 3：文本 / 向量模型编辑与向导 Step 2 ----
  if (view === 'edit-text') {
    const isRetrieval = profile.kind === 'embedding' || profile.kind === 'rerank';
    return (
      <section className="settings-section">
        <div className="models-subbar">
          <button type="button" className="secondary" onClick={() => setView(wizardMode ? 'wizard-type' : 'list')}>
            <ChevronLeft size={15} />{wizardMode ? '上一步' : '返回列表'}
          </button>
          <span className="muted small">
            {wizardMode ? '第 2 步 / 共 2 步 · 填写服务与模型' : (profile.name || '编辑模型')}
          </span>
          {!wizardMode && profile.id && (
            <button type="button" className="tiny danger" style={{ marginLeft: 'auto' }} onClick={() => void deleteTextModel()}>
              <Trash2 size={14} />删除
            </button>
          )}
        </div>
        <div className="settings-form text-model-form">
          <div className="form-grid two">
            <label>服务名称<input value={profile.serviceName ?? ''} onChange={(e) => updateProfile('serviceName', e.target.value)} placeholder="例如：DeepSeek / OpenAI" /></label>
            <label>模型备注<input value={profile.name} onChange={(e) => updateProfile('name', e.target.value)} placeholder="例如：正文 / 填表" /></label>
          </div>
          <div className="form-grid two">
            <label>协议
              <Select
                value={profile.kind}
                ariaLabel="协议"
                onChange={(val) => { updateProfile('kind', val); updateProfile('endpoint', endpoints[val] ?? profile.endpoint); }}
                options={isRetrieval ? [
                  { value: 'embedding', label: '向量（Embedding）' },
                  { value: 'rerank', label: '重排（Rerank）' },
                ] : [
                  { value: 'openai', label: 'OpenAI 兼容' },
                  { value: 'responses', label: 'OpenAI Responses' },
                  { value: 'claude', label: 'Claude' },
                  { value: 'gemini', label: 'Gemini' },
                  { value: 'embedding', label: '向量（Embedding）' },
                  { value: 'rerank', label: '重排（Rerank）' },
                ]}
              />
            </label>
            <label>API 地址<input value={profile.endpoint} onChange={(e) => updateProfile('endpoint', e.target.value)} spellCheck={false} /></label>
          </div>
          <div className="form-grid two">
            <label>
              服务 API Key
              <span className="model-fetch-row">
                <span className={`key-state ${keyPresent ? 'ok' : ''}`}>{keyPresent === null ? '' : keyPresent ? '已保存 Key' : '未配置 Key'}</span>
                <button type="button" className="tiny" onClick={(e) => { e.preventDefault(); e.stopPropagation(); setShowKey((v) => !v); }}>{showKey ? '隐藏' : '显示'}</button>
              </span>
              <input type={showKey ? 'text' : 'password'} value={apiKey} onChange={(e) => setApiKey(e.target.value)} placeholder={profile.id ? '留空保留原 Key' : '输入 API Key'} autoComplete="off" />
            </label>
            <label>
              模型
              <span className="model-fetch-row">
                <button
                  type="button"
                  className="tiny"
                  disabled={fetchingModels || !profile.endpoint.trim()}
                  onClick={async (e) => {
                    e.preventDefault(); e.stopPropagation();
                    setFetchingModels(true); setTestResult('正在获取模型列表…');
                    try {
                      const names = await api.listProfileModels(profile.id, profile.endpoint, profile.kind, apiKey || undefined);
                      setAvailableModels(names);
                      setTestResult(`已获取 ${names.length} 个模型`);
                    } catch (reason) { setTestResult(`获取模型列表失败：${String(reason)}`); }
                    finally { setFetchingModels(false); }
                  }}
                >
                  <RefreshCw size={13} className={fetchingModels ? 'spin' : undefined} />获取模型列表
                </button>
              </span>
              <input list="profile-model-options" value={profile.model} onChange={(e) => updateProfile('model', e.target.value)} placeholder="例如 deepseek-chat / claude-sonnet-4-5" spellCheck={false} />
            </label>
          </div>
          <datalist id="profile-model-options">{availableModels.map((n) => <option key={n} value={n} />)}</datalist>
          {isRetrieval ? (
            <label>检索服务商
              <Select value={profile.style ?? ''} ariaLabel="检索服务商" onChange={(val) => updateProfile('style', val)} options={[
                { value: '', label: '自动识别' },
                { value: 'openai', label: 'OpenAI / 硅基 / Jina' },
                { value: 'gemini', label: 'Gemini' },
                { value: 'cohere', label: 'Cohere' },
                { value: 'voyage', label: 'Voyage' },
              ]} />
            </label>
          ) : (
            <>
              <div className="form-grid two">
                <div className="choice-chips-field">
                  <SliderField label="温度" min={0} max={2} step={0.1} value={profile.temperature} displayValue={profile.temperature.toFixed(1)} minLabel="严谨 0.0" maxLabel="发散 2.0" onChange={(v) => updateProfile('temperature', v)} />
                </div>
                <label>最大输出 Token
                  <div className="choice-chips-field">
                    <Chips ariaLabel="最大输出 Token" value={String(profile.maxTokens)} onChange={(v) => updateProfile('maxTokens', Number(v))} options={[
                      { value: '2048', label: '2K' }, { value: '4096', label: '4K' }, { value: '8192', label: '8K' }, { value: '16384', label: '16K' }, { value: '32768', label: '32K' },
                    ]} />
                    <input type="number" min="1" max="200000" value={profile.maxTokens} onChange={(e) => updateProfile('maxTokens', Number(e.target.value))} />
                  </div>
                </label>
              </div>
              <div className="form-grid two">
                <label>思考强度
                  <div className="choice-chips-field">
                    <Chips ariaLabel="思考强度" value={profile.reasoning ?? ''} onChange={(v) => updateProfile('reasoning', v || null)} options={[
                      { value: '', label: '自动' }, { value: 'minimal', label: '最低' }, { value: 'low', label: '低' }, { value: 'medium', label: '中' }, { value: 'high', label: '高' }, { value: 'max', label: '最高' },
                    ]} />
                  </div>
                </label>
                <label>上下文长度（0 不限）
                  <div className="choice-chips-field">
                    <Chips ariaLabel="上下文长度" value={String(profile.contextSize ?? 0)} onChange={(v) => updateProfile('contextSize', Number(v))} options={CONTEXT_CHIPS} />
                    <input type="number" min="0" max="2000000" step="1024" value={profile.contextSize ?? 0} onChange={(e) => updateProfile('contextSize', Math.max(0, Number(e.target.value) || 0))} />
                  </div>
                </label>
              </div>
            </>
          )}
          {testResult && <p className="test-banner">{testResult}</p>}
          <footer className="section-actions">
            {profile.id && (
              <button
                type="button"
                disabled={testing}
                onClick={async () => {
                  setTesting(true); setTestResult('正在连接…');
                  try { const ans = await api.testProfile(profile.id); setTestResult(`连通成功，模型回复：${ans || '(空)'}`); }
                  catch (reason) { setTestResult(`连接失败：${String(reason)}`); }
                  finally { setTesting(false); }
                }}
              >
                <RefreshCw size={14} className={testing ? 'spin' : undefined} />测试连接
              </button>
            )}
            <button type="button" className="primary" disabled={saving} onClick={() => void saveTextModel()}>
              <Save size={15} />{saving ? '保存中…' : '保存配置'}
            </button>
          </footer>
        </div>
      </section>
    );
  }

  // ---- 视图 4：生图 / 语音服务编辑与向导 Step 2 ----
  const svc = editingMedia!;
  const svcApi = mediaKind === 'image' ? (imageApiFromString(svc.api) ?? imageApiOf(svc)) : 'openai';
  const svcInfo = IMAGE_APIS.find((i) => i.id === svcApi) ?? IMAGE_APIS[0];
  const svcPresets = IMAGE_MODEL_PRESETS[svcApi] ?? [svcInfo.defaultModel];
  const hasSavedKey = Boolean(mediaKeyState[`${mediaKind}:${svc.id}`]);

  return (
    <section className="settings-section">
      <div className="models-subbar">
        <button type="button" className="secondary" onClick={() => setView(wizardMode ? 'wizard-type' : 'list')}>
          <ChevronLeft size={15} />{wizardMode ? '上一步' : '返回列表'}
        </button>
        <span className="muted small">
          {wizardMode ? `第 2 步 / 共 2 步 · 配置${mediaKind === 'image' ? '生图' : '语音'}服务` : (svc.name || '编辑服务')}
        </span>
        {!wizardMode && (
          <button type="button" className="tiny danger" style={{ marginLeft: 'auto' }} onClick={() => void deleteMediaModel()}>
            <Trash2 size={14} />删除
          </button>
        )}
      </div>
      <div className="settings-form">
        {mediaKind === 'image' && (
          <label>图片后端
            <Chips
              value={svcApi}
              ariaLabel="图片后端"
              onChange={(val) => {
                const nextApi = val as ImageApi;
                const nextInfo = IMAGE_APIS.find((i) => i.id === nextApi) ?? IMAGE_APIS[0];
                setEditingMedia({
                  ...svc,
                  api: nextApi,
                  endpoint: nextInfo.defaultEndpoint,
                  model: nextInfo.defaultModel,
                });
              }}
              options={IMAGE_APIS.map((item) => ({ value: item.id, label: item.label }))}
            />
          </label>
        )}
        <div className="form-grid two">
          <label>服务名称<input value={svc.name} onChange={(e) => setEditingMedia({ ...svc, name: e.target.value })} /></label>
          <label>API 地址<input value={svc.endpoint} onChange={(e) => setEditingMedia({ ...svc, endpoint: e.target.value })} spellCheck={false} /></label>
        </div>
        <div className="form-grid two">
          <label>模型
            <input
              list={mediaKind === 'image' ? 'image-model-presets' : undefined}
              value={svc.model}
              onChange={(e) => setEditingMedia({ ...svc, model: e.target.value })}
              spellCheck={false}
            />
            {mediaKind === 'image' && (
              <datalist id="image-model-presets">{svcPresets.map((m) => <option key={m} value={m} />)}</datalist>
            )}
          </label>
          <label>
            API Key（{hasSavedKey ? '已保存' : '未配置'}）
            <input
              type="password"
              value={mediaKeyInput}
              onChange={(e) => setMediaKeyInput(e.target.value)}
              placeholder={hasSavedKey ? '留空保留原 Key' : '输入 API Key'}
              autoComplete="off"
            />
          </label>
        </div>
        {mediaKind === 'tts' && (
          <label>默认音色<input value={svc.voice ?? ''} onChange={(e) => setEditingMedia({ ...svc, voice: e.target.value })} placeholder="例如 alloy" /></label>
        )}
        {mediaNotice && <p className="test-banner">{mediaNotice}</p>}
        <footer className="section-actions">
          <button type="button" disabled={testingMedia} onClick={() => void testCurrentMedia()}>
            <Activity size={14} />{testingMedia ? '测试中…' : '测试连接'}
          </button>
          <button type="button" className="primary" disabled={saving} onClick={() => void saveMediaModel()}>
            <Save size={15} />{saving ? '保存中…' : '保存配置'}
          </button>
        </footer>
      </div>
    </section>
  );
}
