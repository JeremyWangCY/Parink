import { describe, expect, it } from 'vitest';
import {
  defaultBackendSettings,
  familyOfApi,
  IMAGE_APIS,
  imageApiFromString,
  imageApiOf,
  migrateBackendSettingsFromServices,
  paramSetForApi,
  parseBackendSettingsMap,
  upsertBackendService,
} from './imageBackend';

describe('IMAGE_APIS', () => {
  it('mirrors the five Kotlin ImageApi entries in order', () => {
    expect(IMAGE_APIS.map((item) => [item.id, item.label, item.defaultEndpoint, item.defaultModel, item.needsKey])).toEqual([
      ['openai', 'OpenAI 兼容', 'https://api.openai.com/v1', 'gpt-image-1', true],
      ['sd_webui', 'SD WebUI', 'http://127.0.0.1:7860', 'sd_xl_base_1.0', false],
      ['comfyui', 'ComfyUI', 'http://127.0.0.1:8188', 'sd_xl_base_1.0.safetensors', false],
      ['novelai', 'NovelAI', 'https://image.novelai.net', 'nai-diffusion-4-5-full', true],
      ['gemini', 'Gemini', 'https://generativelanguage.googleapis.com/v1beta', 'gemini-2.5-flash-image', true],
    ]);
  });
});

describe('imageApiFromString / imageApiOf', () => {
  it('accepts aliases and rejects unknown values', () => {
    expect(imageApiFromString('SD-WEBUI')).toBe('sd_webui');
    expect(imageApiFromString('comfy')).toBe('comfyui');
    expect(imageApiFromString('nai')).toBe('novelai');
    expect(imageApiFromString('mystery')).toBeNull();
  });

  it('classifies services by api, vendor, endpoint and model', () => {
    expect(imageApiOf({ api: 'gemini' })).toBe('gemini');
    expect(imageApiOf({ vendor: 'novelai', endpoint: 'https://example.test', model: 'x' })).toBe('novelai');
    expect(imageApiOf({ endpoint: 'https://image.novelai.net', model: 'nai-diffusion-5-full' })).toBe('novelai');
    expect(imageApiOf({ endpoint: 'http://127.0.0.1:8188', model: 'sd_xl_base_1.0.safetensors' })).toBe('comfyui');
    expect(imageApiOf({ endpoint: 'http://127.0.0.1:7860', model: 'sd_xl_base_1.0' })).toBe('sd_webui');
    expect(imageApiOf({ endpoint: 'https://generativelanguage.googleapis.com/v1beta', model: 'gemini-2.5-flash-image' })).toBe('gemini');
    expect(imageApiOf({ endpoint: 'https://api.openai.com/v1', model: 'gpt-image-1' })).toBe('openai');
  });
});

describe('familyOfApi / paramSetForApi', () => {
  it('maps backends to prompt families and conditional fields', () => {
    expect(familyOfApi('novelai')).toBe('novelai');
    expect(familyOfApi('sd_webui')).toBe('sd');
    expect(familyOfApi('comfyui')).toBe('sd');
    expect(familyOfApi('openai')).toBe('natural');
    expect(familyOfApi('gemini')).toBe('natural');
    expect(paramSetForApi('openai')).toEqual({ style: true, workflow: false, sampling: false, negative: false, naturalLanguage: true, needsKey: true });
    expect(paramSetForApi('sd_webui')).toEqual({ style: false, workflow: false, sampling: true, negative: true, naturalLanguage: false, needsKey: false });
    expect(paramSetForApi('comfyui')).toEqual({ style: false, workflow: true, sampling: true, negative: true, naturalLanguage: false, needsKey: false });
    expect(paramSetForApi('novelai')).toEqual({ style: false, workflow: false, sampling: false, negative: true, naturalLanguage: false, needsKey: true });
    expect(paramSetForApi('gemini')).toEqual({ style: false, workflow: false, sampling: false, negative: false, naturalLanguage: true, needsKey: true });
  });
});

describe('parseBackendSettingsMap', () => {
  it('keeps per-backend endpoint/model/size/sampling isolated', () => {
    const map = parseBackendSettingsMap(JSON.stringify({
      novelai: { endpoint: 'https://nai.example.test', model: 'nai-diffusion-5-full', size: '832x1216' },
      comfyui: { endpoint: 'http://127.0.0.1:8188', model: 'my.safetensors', size: '1024x1024', steps: 30, cfg: 6, sampler: 'euler', workflow: '{"1":{}}' },
    }));
    expect(map.novelai.endpoint).toBe('https://nai.example.test');
    expect(map.novelai.model).toBe('nai-diffusion-5-full');
    expect(map.novelai.size).toBe('832x1216');
    expect(map.comfyui.steps).toBe(30);
    expect(map.comfyui.cfg).toBe(6);
    expect(map.comfyui.sampler).toBe('euler');
    expect(map.comfyui.workflow).toBe('{"1":{}}');
    expect(map.openai).toEqual(defaultBackendSettings('openai'));
    expect(map.sd_webui.endpoint).toBe('http://127.0.0.1:7860');
    expect(map.gemini.model).toBe('gemini-2.5-flash-image');
  });

  it('does not let a later service overwrite a user-edited backend slot', () => {
    const current = parseBackendSettingsMap(JSON.stringify({
      openai: { endpoint: 'https://api.openai.com/v1', model: 'gpt-image-1', size: '1024x1024' },
      novelai: { endpoint: 'https://saved.example.test', model: 'saved-model', size: '832x1216' },
    }));
    const migrated = migrateBackendSettingsFromServices(current, [
      { vendor: 'openai', endpoint: 'https://api.openai.com/v1', model: 'gpt-image-1', size: '1536x1024' },
      { vendor: 'novelai', endpoint: 'https://image.novelai.net', model: 'nai-diffusion-4-5-full', size: '1024x1024' },
    ]);
    expect(migrated.openai.size).toBe('1536x1024');
    expect(migrated.novelai.endpoint).toBe('https://saved.example.test');
    expect(migrated.novelai.model).toBe('saved-model');
  });
});

describe('upsertBackendService', () => {
  it('updates the matching backend entry and leaves others alone', () => {
    const first = upsertBackendService([], 'novelai', { endpoint: 'https://image.novelai.net', model: 'nai-diffusion-4-5-full', size: '832x1216' });
    const next = upsertBackendService(first, 'comfyui', { endpoint: 'http://127.0.0.1:8188', model: 'x.safetensors', size: '1024x1024', steps: 28, cfg: 7, sampler: 'euler_ancestral' });
    const again = upsertBackendService(next, 'novelai', { endpoint: 'https://nai.mirror.test', model: 'nai-diffusion-5-full', size: '1216x832' });
    expect(again).toHaveLength(2);
    expect(again[0].endpoint).toBe('https://nai.mirror.test');
    expect(again[0].model).toBe('nai-diffusion-5-full');
    expect(again[1].model).toBe('x.safetensors');
  });
});
