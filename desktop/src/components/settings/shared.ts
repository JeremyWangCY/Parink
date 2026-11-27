import type { ImageFamily } from '../../types';
import { familyFromString } from '../../lib/imageFamily';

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

export function parseMedia(text: string | undefined): MediaService[] {
  try {
    const value = JSON.parse(text || '[]');
    return Array.isArray(value)
      ? value.filter((item) => item && typeof item === 'object' && typeof item.id === 'string')
      : [];
  } catch {
    return [];
  }
}

/** 自定义风格 → 家族归属映射表（风格库列表只回摘要，归属单独存在这个设置键里）。 */
export function parsePresetFamilyMap(text: string | undefined): Record<string, ImageFamily> {
  try {
    const value = JSON.parse(text || '{}');
    if (value && typeof value === 'object' && !Array.isArray(value)) {
      const map: Record<string, ImageFamily> = {};
      for (const [key, raw] of Object.entries(value as Record<string, unknown>)) {
        const family = typeof raw === 'string' ? familyFromString(raw) : null;
        if (family) map[key] = family;
      }
      return map;
    }
  } catch {
    /* 映射表损坏时按未知归属处理 */
  }
  return {};
}

export const stageLabels: Record<string, string> = {
  write: '正文',
  review: '评审',
  plan: '构思',
  update: '填表',
  image: '插图',
};

export const stageOrder = ['write', 'review', 'plan', 'update', 'image'];
