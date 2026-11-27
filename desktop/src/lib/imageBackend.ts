import type { ImageFamily } from '../types';

/** Kotlin `ImageApi` 五个生图后端，id 与 Rust `imagegen::ImageApi::as_str` 对齐。 */
export type ImageApi = 'openai' | 'sd_webui' | 'comfyui' | 'novelai' | 'gemini';

export interface ImageApiInfo {
  id: ImageApi;
  label: string;
  defaultEndpoint: string;
  defaultModel: string;
  needsKey: boolean;
}

/** 与 `ImageSettings.kt` `ImageApi` 枚举顺序、标签、默认地址/模型、needsKey 一致。 */
export const IMAGE_APIS: ImageApiInfo[] = [
  { id: 'openai', label: 'OpenAI 兼容', defaultEndpoint: 'https://api.openai.com/v1', defaultModel: 'gpt-image-1', needsKey: true },
  { id: 'sd_webui', label: 'SD WebUI', defaultEndpoint: 'http://127.0.0.1:7860', defaultModel: 'sd_xl_base_1.0', needsKey: false },
  { id: 'comfyui', label: 'ComfyUI', defaultEndpoint: 'http://127.0.0.1:8188', defaultModel: 'sd_xl_base_1.0.safetensors', needsKey: false },
  { id: 'novelai', label: 'NovelAI', defaultEndpoint: 'https://image.novelai.net', defaultModel: 'nai-diffusion-4-5-full', needsKey: true },
  { id: 'gemini', label: 'Gemini', defaultEndpoint: 'https://generativelanguage.googleapis.com/v1beta', defaultModel: 'gemini-2.5-flash-image', needsKey: true },
];

export const IMAGE_API_IDS: ImageApi[] = IMAGE_APIS.map((item) => item.id);

export interface BackendSettings {
  endpoint: string;
  model: string;
  size: string;
  style?: string;
  workflow?: string;
  steps?: number;
  cfg?: number;
  sampler?: string;
  cfgRescale?: number;
  varietyPlus?: boolean;
  qualityToggle?: boolean;
  ucPreset?: 'heavy' | 'light' | 'none';
}

export interface BackendParamSet {
  style: boolean;
  workflow: boolean;
  sampling: boolean;
  negative: boolean;
  naturalLanguage: boolean;
  needsKey: boolean;
}

export interface ImageServiceLike {
  id?: string;
  endpoint?: string;
  model?: string;
  vendor?: string;
  api?: string;
  size?: string;
  style?: string;
  workflow?: string;
  steps?: number;
  cfg?: number;
  sampler?: string;
  cfgRescale?: number;
  varietyPlus?: boolean;
  qualityToggle?: boolean;
  ucPreset?: 'heavy' | 'light' | 'none';
}

export function imageApiInfo(api: ImageApi): ImageApiInfo {
  return IMAGE_APIS.find((item) => item.id === api) ?? IMAGE_APIS[0];
}

/** 识别枚举名与常见别名；拼写不认识返回 null。 */
export function imageApiFromString(value: string | null | undefined): ImageApi | null {
  switch ((value ?? '').trim().toLowerCase().replace(/-/g, '_')) {
    case 'openai':
    case 'open_ai':
      return 'openai';
    case 'sd_webui':
    case 'sdwebui':
    case 'webui':
    case 'sd':
      return 'sd_webui';
    case 'comfyui':
    case 'comfy':
      return 'comfyui';
    case 'novelai':
    case 'nai':
      return 'novelai';
    case 'gemini':
      return 'gemini';
    default:
      return null;
  }
}

/**
 * 判定纯函数：与 core `imagegen::image_api_of` 同规则。
 * 显式 api/vendor 优先，再按域名、端口、模型名归类。
 */
export function imageApiOf(service: ImageServiceLike): ImageApi {
  const explicit = imageApiFromString(service.api) ?? imageApiFromString(service.vendor);
  if (explicit) return explicit;
  const endpoint = (service.endpoint ?? '').trim().toLowerCase();
  const model = (service.model ?? '').trim().toLowerCase();
  if (
    model.startsWith('nai')
    || endpoint.includes('novelai.net')
    || endpoint.includes('generate-image')
  ) {
    return 'novelai';
  }
  if (endpoint.includes('generativelanguage.googleapis.com') || (model.startsWith('gemini') && model.includes('image'))) {
    return 'gemini';
  }
  if (endpoint.includes('comfy') || endpoint.includes(':8188') || model.endsWith('.safetensors')) {
    return 'comfyui';
  }
  if (
    endpoint.includes(':7860')
    || endpoint.includes('sdapi')
    || model.includes('sd_xl')
    || model.includes('sdxl')
    || model.includes('stable-diffusion')
  ) {
    return 'sd_webui';
  }
  return 'openai';
}

export function familyOfApi(api: ImageApi): ImageFamily {
  switch (api) {
    case 'novelai':
      return 'novelai';
    case 'sd_webui':
    case 'comfyui':
      return 'sd';
    case 'openai':
    case 'gemini':
      return 'natural';
  }
}

/** 设置页跟随后端显示的条件参数；对齐 Kotlin ImageConfig / ServiceList。 */
export function paramSetForApi(api: ImageApi): BackendParamSet {
  switch (api) {
    case 'openai':
      return { style: true, workflow: false, sampling: false, negative: false, naturalLanguage: true, needsKey: true };
    case 'sd_webui':
      return { style: false, workflow: false, sampling: true, negative: true, naturalLanguage: false, needsKey: false };
    case 'comfyui':
      return { style: false, workflow: true, sampling: true, negative: true, naturalLanguage: false, needsKey: false };
    case 'novelai':
      return { style: false, workflow: false, sampling: true, negative: true, naturalLanguage: false, needsKey: true };
    case 'gemini':
      return { style: false, workflow: false, sampling: false, negative: false, naturalLanguage: true, needsKey: true };
  }
}

export function defaultBackendSettings(api: ImageApi): BackendSettings {
  const info = imageApiInfo(api);
  const settings: BackendSettings = {
    endpoint: info.defaultEndpoint,
    model: info.defaultModel,
    size: '1024x1024',
  };
  if (api === 'openai') settings.style = '';
  if (api === 'comfyui') settings.workflow = '';
  if (api === 'sd_webui' || api === 'comfyui') {
    settings.steps = 28;
    settings.cfg = 7;
    settings.sampler = 'euler_ancestral';
  }
  if (api === 'novelai') {
    settings.size = '832x1216';
    settings.steps = 28;
    settings.cfg = 5;
    settings.sampler = 'k_euler_ancestral';
    settings.cfgRescale = 0;
    settings.varietyPlus = false;
    settings.qualityToggle = true;
    settings.ucPreset = 'heavy';
  }
  return settings;
}

function asObject(raw: unknown): Record<string, unknown> {
  return raw && typeof raw === 'object' && !Array.isArray(raw) ? raw as Record<string, unknown> : {};
}

function textField(object: Record<string, unknown>, key: string): string {
  const value = object[key];
  return typeof value === 'string' ? value : '';
}

export function parseOneBackendSettings(api: ImageApi, raw: unknown): BackendSettings {
  const defaults = defaultBackendSettings(api);
  const object = asObject(raw);
  const next: BackendSettings = {
    endpoint: textField(object, 'endpoint') || textField(object, 'baseUrl') || defaults.endpoint,
    model: textField(object, 'model') || defaults.model,
    size: textField(object, 'size') || defaults.size,
  };
  const style = textField(object, 'style');
  if (style || api === 'openai') next.style = style;
  const workflow = textField(object, 'workflow');
  if (workflow || api === 'comfyui') next.workflow = workflow;
  if (api === 'sd_webui' || api === 'comfyui' || api === 'novelai') {
    const steps = object.steps;
    const cfg = object.cfg;
    const sampler = textField(object, 'sampler');
    next.steps = typeof steps === 'number' && Number.isFinite(steps) ? steps : defaults.steps;
    next.cfg = typeof cfg === 'number' && Number.isFinite(cfg) ? cfg : defaults.cfg;
    next.sampler = sampler || defaults.sampler;
  }
  if (api === 'novelai') {
    const rescale = object.cfgRescale;
    next.cfgRescale = typeof rescale === 'number' && Number.isFinite(rescale) ? rescale : defaults.cfgRescale;
    next.varietyPlus = typeof object.varietyPlus === 'boolean' ? object.varietyPlus : defaults.varietyPlus;
    next.qualityToggle = typeof object.qualityToggle === 'boolean' ? object.qualityToggle : defaults.qualityToggle;
    const uc = textField(object, 'ucPreset').toLowerCase();
    next.ucPreset = (uc === 'heavy' || uc === 'light' || uc === 'none') ? uc : defaults.ucPreset;
  }
  return next;
}

/** 解析 `image_backend_settings`；缺省的后端用 Kotlin 默认地址/模型补齐，互不覆盖。 */
export function parseBackendSettingsMap(raw: string | undefined): Record<ImageApi, BackendSettings> {
  let parsed: Record<string, unknown> = {};
  try {
    const value = JSON.parse(raw || '{}');
    if (value && typeof value === 'object' && !Array.isArray(value)) parsed = value as Record<string, unknown>;
  } catch { /* 损坏时按默认槽位处理 */ }
  const map = {} as Record<ImageApi, BackendSettings>;
  for (const api of IMAGE_API_IDS) {
    map[api] = parseOneBackendSettings(api, parsed[api]);
  }
  return map;
}

/**
 * 用已有 image_services 填还没被用户改过的槽位（仍是默认地址/模型的才迁移），
 * 已经单独保存过的后端不被服务列表覆盖。
 */
export function migrateBackendSettingsFromServices(
  current: Record<ImageApi, BackendSettings>,
  services: ImageServiceLike[],
): Record<ImageApi, BackendSettings> {
  const next = { ...current };
  const seen = new Set<ImageApi>();
  for (const service of services) {
    const api = imageApiOf(service);
    if (seen.has(api)) continue;
    seen.add(api);
    const defaults = defaultBackendSettings(api);
    const slot = next[api];
    const untouched = slot.endpoint === defaults.endpoint && slot.model === defaults.model;
    if (!untouched) continue;
    next[api] = parseOneBackendSettings(api, {
      endpoint: service.endpoint,
      model: service.model,
      size: service.size,
      style: service.style,
      workflow: service.workflow,
      steps: service.steps,
      cfg: service.cfg,
      sampler: service.sampler,
      cfgRescale: service.cfgRescale,
      varietyPlus: service.varietyPlus,
      qualityToggle: service.qualityToggle,
      ucPreset: service.ucPreset,
    });
  }
  return next;
}

export function upsertBackendService(
  services: ImageServiceLike[],
  api: ImageApi,
  settings: BackendSettings,
): ImageServiceLike[] {
  const info = imageApiInfo(api);
  const index = services.findIndex((item) => (item.api ? imageApiFromString(item.api) : imageApiOf(item)) === api);
  const base = index >= 0 ? services[index] : { id: api, name: info.label };
  const updated: ImageServiceLike = {
    ...base,
    id: base.id || api,
    endpoint: settings.endpoint,
    model: settings.model,
    size: settings.size,
    style: settings.style,
    workflow: settings.workflow,
    steps: settings.steps,
    cfg: settings.cfg,
    sampler: settings.sampler,
    cfgRescale: settings.cfgRescale,
    varietyPlus: settings.varietyPlus,
    qualityToggle: settings.qualityToggle,
    ucPreset: settings.ucPreset,
    vendor: api,
    api,
  };
  if (index >= 0) {
    return services.map((item, i) => (i === index ? updated : item));
  }
  return [...services, updated];
}

export function selectedBackendService(services: ImageServiceLike[], api: ImageApi): ImageServiceLike | undefined {
  return services.find((item) => (item.api ? imageApiFromString(item.api) : imageApiOf(item)) === api);
}
