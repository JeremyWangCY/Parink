import { useEffect, useRef, useState } from 'react';
import { Download, GalleryVerticalEnd, Import, KeyRound, RefreshCw, Save, Sparkles, Trash2 } from '../icons';
import { api } from '../../lib/api';
import type { DocumentSummary, GalleryGroup, Illustration, ImageFamily, ImagePreset } from '../../types';
import { familyFromString, filterImagePresets, joinPositive, paramSetForFamily, splitPositive } from '../../lib/imageFamily';
import {
  familyOfApi, IMAGE_APIS, imageApiFromString, imageApiOf, migrateBackendSettingsFromServices,
  paramSetForApi, parseBackendSettingsMap, upsertBackendService,
  type BackendSettings, type ImageApi,
} from '../../lib/imageBackend';
import { Select } from '../Select';
import { Segmented } from '../Segmented';
import { Stepper } from '../Stepper';
import { Switch } from '../Switch';
import { useConfirm } from '../ConfirmDialog';
import { parseMedia, parsePresetFamilyMap, type MediaService } from './shared';

export function IllustrationPanel({
  settings,
  styles,
  stylePresets,
  saveSetting,
  notify,
  onOpenModels,
  onSaveStyle,
  onDeleteStyle,
}: {
  settings: Record<string, string>;
  styles: DocumentSummary[];
  stylePresets: ImagePreset[];
  saveSetting: (key: string, value: string | null) => Promise<void>;
  notify: (message: string) => void;
  onOpenModels: () => void;
  onSaveStyle: (name: string, data: unknown) => Promise<void>;
  onDeleteStyle: (name: string) => Promise<void>;
}) {
  const [subTab, setSubTab] = useState<'settings' | 'gallery'>('settings');
  const imageServices = parseMedia(settings.image_services);
  const [services, setServices] = useState<MediaService[]>(imageServices);
  useEffect(() => setServices(parseMedia(settings.image_services)), [settings.image_services]);

  const [backend, setBackend] = useState<ImageApi>(() => (
    imageApiFromString(settings.image_backend)
    ?? (imageServices[0] ? imageApiOf(imageServices[0]) : 'openai')
  ));
  const [backendMap, setBackendMap] = useState(() => migrateBackendSettingsFromServices(
    parseBackendSettingsMap(settings.image_backend_settings),
    imageServices,
  ));

  useEffect(() => {
    const next = migrateBackendSettingsFromServices(
      parseBackendSettingsMap(settings.image_backend_settings),
      parseMedia(settings.image_services),
    );
    setBackendMap((current) => (JSON.stringify(current) === JSON.stringify(next) ? current : next));
    const nextBackend = imageApiFromString(settings.image_backend);
    if (nextBackend) setBackend((current) => (current === nextBackend ? current : nextBackend));
  }, [settings.image_backend, settings.image_backend_settings, settings.image_services]);

  const family: ImageFamily = familyOfApi(backend);
  const promptParams = paramSetForFamily(family);
  const params = paramSetForApi(backend);
  const slot = backendMap[backend];
  const sizeOptions = ['832x1216', '1216x832', '1024x1024', '512x768', '1024x1536', '1536x1024'];

  const persistBackendMap = async (next: Record<ImageApi, BackendSettings>, apiKey: ImageApi) => {
    setBackendMap(next);
    await saveSetting('image_backend_settings', JSON.stringify(next));
    const nextServices = upsertBackendService(services, apiKey, next[apiKey]) as MediaService[];
    setServices(nextServices);
    await saveSetting('image_services', JSON.stringify(nextServices));
    const service = nextServices.find((item) => (item.api ? imageApiFromString(item.api) : imageApiOf(item)) === apiKey);
    await saveSetting('image_service_id', service?.id ?? apiKey);
    if (next[apiKey].size) await saveSetting('illustration_size', next[apiKey].size);
  };

  const updateSlot = async (patch: Partial<BackendSettings>) => {
    await persistBackendMap({ ...backendMap, [backend]: { ...backendMap[backend], ...patch } }, backend);
  };

  const selectService = async (serviceId: string) => {
    const chosen = services.find((item) => item.id === serviceId);
    if (!chosen) return;
    const apiKey = imageApiFromString(chosen.api) ?? imageApiOf(chosen);
    const current = backendMap[apiKey];
    const nextSlot: BackendSettings = {
      ...current,
      endpoint: chosen.endpoint || current.endpoint,
      model: chosen.model || current.model,
      size: chosen.size || current.size,
      style: chosen.style ?? current.style,
      workflow: chosen.workflow ?? current.workflow,
      steps: chosen.steps ?? current.steps,
      cfg: chosen.cfg ?? current.cfg,
      sampler: chosen.sampler ?? current.sampler,
    };
    const nextMap = { ...backendMap, [apiKey]: nextSlot };
    setBackend(apiKey);
    setBackendMap(nextMap);
    await saveSetting('image_service_id', chosen.id);
    await saveSetting('image_backend', apiKey);
    await saveSetting('image_backend_settings', JSON.stringify(nextMap));
    if (nextSlot.size) await saveSetting('illustration_size', nextSlot.size);
  };

  const activeServiceId = settings.image_service_id
    && services.some((item) => item.id === settings.image_service_id)
    ? settings.image_service_id
    : (services.find((item) => (item.api ? imageApiFromString(item.api) : imageApiOf(item)) === backend)?.id ?? services[0]?.id ?? '');

  const familyMap = parsePresetFamilyMap(settings.image_preset_families);
  const customPresets: ImagePreset[] = stylePresets.map((item) => ({
    ...item,
    family: item.family ?? familyMap[item.name] ?? null,
  }));
  const matches = filterImagePresets(customPresets, family);
  const importInputRef = useRef<HTMLInputElement | null>(null);

  const [activePreset, setActivePreset] = useState<string | null>(
    settings.active_style && customPresets.some((item) => item.name === settings.active_style)
      ? settings.active_style
      : null,
  );
  const [styleName, setStyleName] = useState(settings.active_style ?? '');
  const [styleFamily, setStyleFamily] = useState<ImageFamily>(family);
  const initialParts = splitPositive(settings.illustration_prompt ?? '');
  const [styleFront, setStyleFront] = useState(initialParts.front);
  const [styleBack, setStyleBack] = useState(initialParts.back);
  const [styleNegative, setStyleNegative] = useState(settings.illustration_negative ?? '');

  useEffect(() => {
    const parts = splitPositive(settings.illustration_prompt ?? '');
    setStyleFront((current) => (current === parts.front ? current : parts.front));
    setStyleBack((current) => (current === parts.back ? current : parts.back));
    const negative = settings.illustration_negative ?? '';
    setStyleNegative((current) => (current === negative ? current : negative));
    if (settings.active_style && stylePresets.some((item) => item.name === settings.active_style)) {
      setActivePreset((current) => (current === settings.active_style ? current : settings.active_style));
      setStyleName((current) => (current === settings.active_style ? current : settings.active_style ?? current));
    }
  }, [settings.illustration_prompt, settings.illustration_negative, settings.active_style, stylePresets]);

  const persistWorking = async (front: string, back: string, negative: string) => {
    await saveSetting('illustration_prompt', joinPositive(front, back) || null);
    await saveSetting('illustration_negative', negative.trim() || null);
  };

  const applyPreset = (preset: ImagePreset) => {
    const parts = splitPositive(preset.positive);
    setActivePreset(preset.name);
    setStyleName(preset.name);
    setStyleFront(parts.front);
    setStyleBack(parts.back);
    setStyleNegative(preset.negative);
    setStyleFamily(preset.family ?? family);
    void saveSetting('active_style', preset.name);
    void persistWorking(parts.front, parts.back, preset.negative);
    if (preset.size) {
      void saveSetting('illustration_size', preset.size);
      void updateSlot({ size: preset.size });
    }
  };

  const saveStyle = async () => {
    const name = styleName.trim() || '未命名';
    const positive = joinPositive(styleFront, styleBack);
    const previous = activePreset && activePreset !== name
      && (styles.some((item) => item.name === activePreset) || stylePresets.some((item) => item.name === activePreset))
      ? activePreset
      : null;
    await onSaveStyle(name, { prompt: positive, positive, negative: styleNegative, size: slot.size || '1024x1024', family: styleFamily });
    const nextMap = { ...familyMap, [name]: styleFamily };
    if (previous) delete nextMap[previous];
    await saveSetting('image_preset_families', JSON.stringify(nextMap));
    await saveSetting('active_style', name);
    await persistWorking(styleFront, styleBack, styleNegative);
    if (previous) await onDeleteStyle(previous);
    setActivePreset(name);
    setStyleName(name);
  };

  const exportPresets = () => {
    const selected = activePreset ? customPresets.find((item) => item.name === activePreset) : null;
    const payload = selected
      ? selected
      : customPresets.length > 0
        ? { presets: customPresets }
        : {
          name: styleName.trim() || '未命名风格',
          positive: joinPositive(styleFront, styleBack),
          negative: styleNegative,
          size: slot.size || '1024x1024',
          family: styleFamily,
        };
    const fileName = selected
      ? `parink-style-${selected.name}.json`
      : customPresets.length > 0
        ? 'parink-style-presets.json'
        : `parink-style-${styleName.trim() || 'custom'}.json`;
    const blob = new Blob([JSON.stringify(payload, null, 2)], { type: 'application/json' });
    const url = URL.createObjectURL(blob);
    const link = document.createElement('a');
    link.href = url;
    link.download = fileName;
    link.click();
    URL.revokeObjectURL(url);
    notify(selected ? `已导出预设「${selected.name}」` : customPresets.length > 0 ? `已导出 ${customPresets.length} 个风格预设` : '已导出当前风格配置');
  };

  const importPresetsFromFile = async (file: File) => {
    try {
      const parsed = JSON.parse(await file.text()) as unknown;
      const rawList = Array.isArray(parsed)
        ? parsed
        : (parsed && typeof parsed === 'object' && Array.isArray((parsed as { presets?: unknown[] }).presets))
          ? (parsed as { presets: unknown[] }).presets
          : [parsed];
      const nextMap = { ...familyMap };
      let importedCount = 0;
      let firstPreset: ImagePreset | null = null;
      for (const entry of rawList) {
        if (!entry || typeof entry !== 'object') continue;
        const item = entry as Record<string, unknown>;
        const name = String(item.name ?? '').trim() || file.name.replace(/\.json$/i, '') || `导入预设 ${importedCount + 1}`;
        const positive = String(item.positive ?? item.prompt ?? '');
        const negative = String(item.negative ?? '');
        const size = typeof item.size === 'string' && item.size.trim() ? item.size.trim() : undefined;
        const fam = familyFromString(typeof item.family === 'string' ? item.family : null) ?? family;
        await onSaveStyle(name, { prompt: positive, positive, negative, size, family: fam });
        nextMap[name] = fam;
        if (!firstPreset) firstPreset = { name, positive, negative, size, family: fam };
        importedCount += 1;
      }
      if (importedCount === 0) {
        notify('未在 JSON 中找到有效的风格预设');
        return;
      }
      await saveSetting('image_preset_families', JSON.stringify(nextMap));
      if (firstPreset) applyPreset(firstPreset);
      notify(`已导入 ${importedCount} 个风格预设`);
    } catch (reason) {
      notify(`导入预设失败：${String(reason)}`);
    }
  };

  const selectedMatch = activePreset ? matches.find((item) => item.preset.name === activePreset) : null;

  return (
    <div className="illustration-merged-wrap">
      <div className="illustration-subnav">
        <Segmented
          value={subTab}
          ariaLabel="插图视图"
          onChange={(v) => setSubTab(v as 'settings' | 'gallery')}
          options={[
            { value: 'settings', label: '生图设置' },
            { value: 'gallery', label: '图库' },
          ]}
        />
      </div>
      {subTab === 'gallery' ? (
        <GalleryPanel settings={settings} saveSetting={saveSetting} notify={notify} />
      ) : (
        <section className="settings-section two-column illustration-section">
          <div className="settings-form">
            <div className="toolbar-row" style={{ justifyContent: 'space-between', alignItems: 'center' }}>
              <div style={{ display: 'inline-flex', alignItems: 'center', gap: 10 }}>
                <Switch label="启用插图" checked={settings.illustration_enabled === 'true'} onChange={(checked) => void saveSetting('illustration_enabled', checked ? 'true' : 'false')} />
                <strong>启用插图</strong>
              </div>
              <button type="button" className="secondary" onClick={onOpenModels}><KeyRound size={14} />管理生图服务 →</button>
            </div>
            <label>生图模型<Select
              value={services.length > 0 ? activeServiceId : ''}
              ariaLabel="生图模型"
              onChange={(id) => { if (id) void selectService(id); }}
              options={services.length > 0
                ? services.map((service) => {
                  const svcApi = imageApiFromString(service.api) ?? imageApiOf(service);
                  const svcInfo = IMAGE_APIS.find((item) => item.id === svcApi) ?? IMAGE_APIS[0];
                  return { value: service.id, label: `${service.name || svcInfo.label} · ${service.model || svcInfo.defaultModel}` };
                })
                : [{ value: '', label: '未配置，点「管理生图服务 →」添加' }]}
            /></label>
            <label>尺寸<Select value={slot.size} ariaLabel="图片尺寸" onChange={(size) => void updateSlot({ size })} options={[
              ...(!sizeOptions.includes(slot.size) && slot.size ? [{ value: slot.size, label: slot.size }] : []),
              ...sizeOptions.map((item) => ({ value: item, label: item })),
            ]} /></label>
            {params.style && <label>风格<input value={slot.style ?? ''} onChange={(event) => void updateSlot({ style: event.target.value })} placeholder="留空或 vivid / natural" /></label>}
            {params.workflow && <label>工作流<textarea rows={2} value={slot.workflow ?? ''} onChange={(event) => void updateSlot({ workflow: event.target.value })} placeholder="留空使用内置工作流" /></label>}
            {params.sampling && backend === 'novelai' ? (
              <>
                <div className="form-grid three">
                  <label>采样步数<input type="number" min={1} max={50} step={1} value={slot.steps ?? 28} onChange={(e) => { const v = Number(e.target.value); if (Number.isFinite(v)) void updateSlot({ steps: v }); }} /></label>
                  <label>提示词引导<input type="number" min={1} max={20} step={0.1} value={slot.cfg ?? 5} onChange={(e) => { const v = Number(e.target.value); if (Number.isFinite(v)) void updateSlot({ cfg: v }); }} /></label>
                  <label>采样器<Select value={slot.sampler ?? 'k_euler_ancestral'} ariaLabel="采样器" onChange={(sampler) => void updateSlot({ sampler })} options={[
                    { value: 'k_euler', label: 'k_euler' },
                    { value: 'k_euler_ancestral', label: 'k_euler_ancestral' },
                    { value: 'k_dpmpp_2s_ancestral', label: 'k_dpmpp_2s_ancestral' },
                    { value: 'k_dpmpp_2m', label: 'k_dpmpp_2m' },
                    { value: 'k_dpmpp_2m_sde', label: 'k_dpmpp_2m_sde' },
                    { value: 'k_dpmpp_sde', label: 'k_dpmpp_sde' },
                  ]} /></label>
                </div>
                <div className="form-grid two">
                  <label>引导重缩放<input type="number" min={0} max={1} step={0.05} value={slot.cfgRescale ?? 0} onChange={(e) => { const v = Number(e.target.value); if (Number.isFinite(v)) void updateSlot({ cfgRescale: v }); }} /></label>
                  <label>负面预设<Segmented value={slot.ucPreset ?? 'heavy'} ariaLabel="负面预设" onChange={(val) => void updateSlot({ ucPreset: val as 'heavy' | 'light' | 'none' })} options={[
                    { value: 'heavy', label: 'Heavy' },
                    { value: 'light', label: 'Light' },
                    { value: 'none', label: '关闭' },
                  ]} /></label>
                </div>
                <div className="form-grid two">
                  <label className="switch-row"><span><strong>自动质量词</strong><small>追加 very aesthetic, masterpiece, no text</small></span><Switch label="自动质量词" checked={slot.qualityToggle !== false} onChange={(checked) => void updateSlot({ qualityToggle: checked })} /></label>
                  <label className="switch-row"><span><strong>Variety+</strong><small>增强构图多样性</small></span><Switch label="Variety+" checked={Boolean(slot.varietyPlus)} onChange={(checked) => void updateSlot({ varietyPlus: checked })} /></label>
                </div>
              </>
            ) : params.sampling && (
              <div className="form-grid three">
                <label>采样步数<input type="number" min={1} max={150} step={1} value={slot.steps ?? 28} onChange={(e) => { const v = Number(e.target.value); if (Number.isFinite(v)) void updateSlot({ steps: v }); }} /></label>
                <label>CFG<input type="number" min={1} max={30} step={0.5} value={slot.cfg ?? 7} onChange={(e) => { const v = Number(e.target.value); if (Number.isFinite(v)) void updateSlot({ cfg: v }); }} /></label>
                <label>采样器<Select value={slot.sampler ?? 'euler_ancestral'} ariaLabel="采样器" onChange={(sampler) => void updateSlot({ sampler })} options={['euler_ancestral', 'euler', 'dpmpp_2m', 'dpmpp_sde', 'DDIM'].map((item) => ({ value: item, label: item }))} /></label>
              </div>
            )}
            <div className="form-grid three">
              <label>请求间隔<Stepper value={Number(settings.illustration_queue_delay ?? 2)} min={0} max={30} step={1} unit="秒" ariaLabel="请求间隔" onChange={(v) => void saveSetting('illustration_queue_delay', String(v))} /></label>
              <label>超时等待<Stepper value={Number(settings.illustration_timeout ?? 90)} min={15} max={300} step={15} unit="秒" ariaLabel="超时等待" onChange={(v) => void saveSetting('illustration_timeout', String(v))} /></label>
              <label>失败重试<Stepper value={Number(settings.illustration_retry ?? 1)} min={0} max={5} step={1} unit="次" ariaLabel="失败重试" onChange={(v) => void saveSetting('illustration_retry', String(v))} /></label>
            </div>
            <div className="form-grid two">
              <label>前置正面提示词<textarea rows={2} value={styleFront} onChange={(event) => { const value = event.target.value; setStyleFront(value); void persistWorking(value, styleBack, styleNegative); }} placeholder={promptParams.naturalLanguage ? '加在画面描述之前：画风、镜头与整体氛围' : 'masterpiece, best quality, illustration'} /></label>
              <label>后置正面提示词<textarea rows={2} value={styleBack} onChange={(event) => { const value = event.target.value; setStyleBack(value); void persistWorking(styleFront, value, styleNegative); }} placeholder="detailed background, cinematic lighting, depth of field" /></label>
            </div>
            <label>负面提示词<textarea rows={2} value={styleNegative} onChange={(event) => { const value = event.target.value; setStyleNegative(value); void persistWorking(styleFront, styleBack, value); }} placeholder="lowres, bad anatomy, bad hands, text, watermark" /></label>
          </div>
          <div className="settings-form">
            <h3>画风预设</h3>
            <input
              ref={importInputRef}
              type="file"
              accept=".json,application/json"
              style={{ display: 'none' }}
              onChange={(event) => {
                const file = event.target.files?.[0];
                event.target.value = '';
                if (file) void importPresetsFromFile(file);
              }}
            />
            <label>选择预设<Select
              value={activePreset ?? ''}
              ariaLabel="预设"
              onChange={(value) => {
                if (!value) {
                  setActivePreset(null);
                  setStyleName('');
                  void saveSetting('active_style', null);
                  return;
                }
                const picked = customPresets.find((item) => item.name === value);
                if (picked) applyPreset(picked);
              }}
              options={[
                { value: '', label: customPresets.length ? '自定义（不套用预设）' : '暂无已保存预设，可新建或导入' },
                ...matches.map((match) => ({
                  value: match.preset.name,
                  label: `${match.preset.name}${match.preset.family ? ` · ${match.preset.family}` : ''}${!match.available ? '（后端不匹配）' : ''}`,
                })),
              ]}
            /></label>
            {selectedMatch && !selectedMatch.available && selectedMatch.reason && <small className="muted">{selectedMatch.reason}</small>}
            <div className="form-grid two">
              <label>预设名称<input value={styleName} onChange={(event) => setStyleName(event.target.value)} placeholder="例如：雨夜霓虹" /></label>
              <label>归属后端<Segmented value={styleFamily} ariaLabel="归属后端" onChange={(val) => setStyleFamily(val as ImageFamily)} options={[
                { value: 'novelai', label: 'NovelAI' },
                { value: 'sd', label: 'SD / ComfyUI' },
                { value: 'natural', label: '自然语言' },
              ]} /></label>
            </div>
            <div className="key-import-row">
              <button className="primary" onClick={() => void saveStyle()}><Save size={15} />保存预设</button>
              <button className="secondary" onClick={() => importInputRef.current?.click()}><Import size={14} />导入预设</button>
              <button className="secondary" onClick={exportPresets}><Download size={14} />导出预设</button>
              {activePreset && customPresets.some((item) => item.name === activePreset) && (
                <button className="tiny danger" onClick={async () => {
                  const target = activePreset;
                  await onDeleteStyle(target);
                  setActivePreset(null);
                  setStyleName('');
                  await saveSetting('active_style', null);
                  notify(`已删除预设「${target}」`);
                }}><Trash2 size={14} />删除</button>
              )}
            </div>
          </div>
        </section>
      )}
    </div>
  );
}

function GalleryPanel({ settings, saveSetting, notify }: { settings: Record<string, string>; saveSetting: (key: string, value: string | null) => Promise<void>; notify: (message: string) => void }) {
  const confirm = useConfirm();
  const [items, setItems] = useState<DocumentSummary[]>([]);
  const [groups, setGroups] = useState<GalleryGroup[]>([]);
  const [prompt, setPrompt] = useState('');
  const [busy, setBusy] = useState(false);
  const [lightbox, setLightbox] = useState<{ chatId: string; id: string; source: string; prompt: string } | null>(null);
  const imageServices = parseMedia(settings.image_services);
  const selectedImage = imageServices.find((service) => service.id === (settings.image_service_id ?? imageServices[0]?.id)) ?? imageServices[0];

  const reloadIndependent = async () => { setItems(await api.listGallery()); };
  const reloadGroups = async () => { setGroups(await api.listAllIllustrations()); };

  useEffect(() => {
    void reloadIndependent().catch((reason) => notify(String(reason)));
    void reloadGroups().catch((reason) => notify(String(reason)));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const generate = async () => {
    if (!prompt.trim()) return;
    setBusy(true);
    try {
      const item = await api.generateImage(prompt.trim());
      await reloadIndependent();
      setPrompt('');
      notify(`已生成「${item.name}」`);
    } catch (reason) {
      notify(`图片生成失败：${String(reason)}`);
    } finally {
      setBusy(false);
    }
  };
  const openIllustration = async (group: GalleryGroup, record: Illustration) => {
    try {
      const source = await api.illustrationData(group.chatId, record.id);
      setLightbox({ chatId: group.chatId, id: record.id, source, prompt: record.prompt });
    } catch (reason) {
      notify(`打开插图失败：${String(reason)}`);
    }
  };
  const deleteIllustration = async (chatId: string, id: string) => {
    const confirmed = await confirm({
      title: '删除对话插图',
      message: '删除这张插图？删除后无法从本地恢复。',
      confirmLabel: '确认删除',
      tone: 'danger',
    });
    if (!confirmed) return;
    try {
      await api.deleteIllustration(chatId, id);
      if (lightbox?.id === id) setLightbox(null);
      await reloadGroups();
    } catch (reason) {
      notify(`删除插图失败：${String(reason)}`);
    }
  };
  const deleteIndependent = async (item: DocumentSummary) => {
    const confirmed = await confirm({
      title: '删除生成图',
      message: `删除「${item.name}」？删除后无法从本地恢复。`,
      confirmLabel: '确认删除',
      tone: 'danger',
    });
    if (!confirmed) return;
    try {
      await api.deleteImage(item.id);
      await reloadIndependent();
    } catch (reason) {
      notify(`删除图片失败：${String(reason)}`);
    }
  };

  const totalGrouped = groups.reduce((sum, group) => sum + group.illustrations.length, 0);
  return (
    <section className="settings-section gallery-section">
      <div className="gallery-config">
        <label>图片服务<Select value={settings.image_service_id ?? imageServices[0]?.id ?? ''} ariaLabel="图片服务" onChange={(val) => void saveSetting('image_service_id', val || null)} options={[
          { value: '', label: '使用模型页默认服务' },
          ...imageServices.map((service) => ({ value: service.id, label: `${service.name} · ${service.model}` })),
        ]} /></label>
        <p className="security-note">当前服务：<code>{selectedImage ? `${selectedImage.name} · ${selectedImage.model}` : '未登记'}</code>；风格：<code>{selectedImage?.style || '未设置'}</code>；尺寸：<code>{selectedImage?.size || '默认'}</code>。</p>
        <div className="gallery-composer"><textarea rows={3} value={prompt} onChange={(event) => setPrompt(event.target.value)} placeholder="描述画面主体、场景、构图与光线。" /><button className="primary" disabled={busy || !prompt.trim()} onClick={() => void generate()}>{busy ? <RefreshCw size={14} className="spin" /> : <Sparkles size={14} />}{busy ? '生成中…' : '生成并入库'}</button></div>
      </div>
      <h3 style={{ margin: '18px 0 0' }}>独立生成图（{items.length}）</h3>
      {items.length === 0 ? <p className="muted">暂无独立生成图</p> : <div className="gallery-grid">{items.map((item) => <GalleryCard key={item.id} item={item} onDelete={() => deleteIndependent(item)} />)}</div>}
      <h3 style={{ margin: '18px 0 0' }}>对话插图（{totalGrouped}）</h3>
      {groups.length === 0 ? <div className="empty-state"><GalleryVerticalEnd size={36} /><h3>暂无对话插图</h3></div> : groups.map((group) => (
        <div key={group.chatId} className="diagnostic-card">
          <header style={{ display: 'flex', justifyContent: 'space-between', gap: 12, alignItems: 'baseline' }}>
            <strong>{group.chatTitle || '未命名对话'}</strong>
            <small>{group.cardName || '未关联角色卡'} · {group.illustrations.length} 张</small>
          </header>
          <div className="gallery-grid" style={{ marginTop: 10 }}>{group.illustrations.map((record) => <GroupIllustrationThumb key={record.id} group={group} record={record} onPick={() => void openIllustration(group, record)} onDelete={() => void deleteIllustration(group.chatId, record.id)} />)}</div>
        </div>
      ))}
      {lightbox && (
        <div className="modal-backdrop" onMouseDown={(event) => { if (event.target === event.currentTarget) setLightbox(null); }}>
          <section style={{ display: 'flex', flexDirection: 'column', gap: 10, maxWidth: 'min(720px, calc(100vw - 80px))', background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 12, padding: 14 }}>
            <img src={lightbox.source} alt={lightbox.prompt} style={{ maxWidth: '100%', borderRadius: 8 }} />
            <p className="muted" style={{ margin: 0 }}>{lightbox.prompt || '无提示词'}</p>
            <div className="gallery-actions">
              <button onClick={() => void navigator.clipboard.writeText(lightbox.prompt)}>复制提示</button>
              <button onClick={() => void deleteIllustration(lightbox.chatId, lightbox.id)}>删除</button>
              <button onClick={() => setLightbox(null)}>关闭</button>
            </div>
          </section>
        </div>
      )}
    </section>
  );
}

function GroupIllustrationThumb({ group, record, onPick, onDelete }: { group: GalleryGroup; record: Illustration; onPick: () => void; onDelete: () => void }) {
  const [source, setSource] = useState('');
  useEffect(() => {
    let alive = true;
    void api.illustrationData(group.chatId, record.id).then((data) => { if (alive) setSource(data); }).catch(() => { if (alive) setSource(''); });
    return () => { alive = false; };
  }, [group.chatId, record.id]);
  return (
    <article>
      <div className="gallery-image" onClick={onPick} style={{ cursor: 'pointer' }}>{source ? <img src={source} alt={record.prompt} loading="lazy" /> : <div className="gallery-placeholder"><Sparkles size={24} /></div>}</div>
      <small>{record.model || '—'}{record.floor != null ? ` · 第 ${record.floor} 楼` : ''}</small>
      <div className="gallery-actions"><button onClick={onPick}>查看大图</button><button onClick={onDelete}>删除</button></div>
    </article>
  );
}

function GalleryCard({ item, onDelete }: { item: DocumentSummary; onDelete: () => Promise<void> }) {
  const [source, setSource] = useState('');
  useEffect(() => {
    let alive = true;
    void api.imageData(item.id).then((data) => { if (alive) setSource(data); }).catch(() => { if (alive) setSource(''); });
    return () => { alive = false; };
  }, [item.id]);
  return (
    <article>
      <div className="gallery-image">{source ? <img src={source} alt={item.name} loading="lazy" /> : <div className="gallery-placeholder"><Sparkles size={24} /></div>}</div>
      <strong>{item.name}</strong>
      <small>{new Date(item.updatedAt).toLocaleString()}</small>
      <div className="gallery-actions"><button onClick={() => void navigator.clipboard.writeText(item.name)}>复制提示</button><button onClick={() => void onDelete()}>删除</button></div>
    </article>
  );
}
