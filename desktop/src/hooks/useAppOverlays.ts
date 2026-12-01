import { useCallback, useMemo, useReducer } from 'react';
import type { MobileSettingsTab } from '../components/MobileLibrary';
import type { StageTab } from '../components/StageDrawer';
import type { ReviewRecord } from '../types';

export type InspectorDialogTab = 'card' | 'prompt' | 'run';

export interface AppOverlayState {
  mobileInspectorOpen: boolean;
  mobileChatMenuOpen: boolean;
  settingsOpen: boolean;
  settingsInitialTab: MobileSettingsTab;
  cardStudioId: string | null;
  worldbookOpen: boolean;
  worldbookInitialName: string | null;
  openingPicker: boolean;
  previewOpeningIndex: number | null;
  workbenchId: string | null;
  storyOpen: boolean;
  diceOpen: boolean;
  pluginSheetOpen: boolean;
  inspectorDialog: InspectorDialogTab | null;
  debugMessageId: number | null;
  reviewRecord: ReviewRecord | null;
  stageOpen: boolean;
  stageTab: StageTab;
  immersed: boolean;
  galleryOpen: boolean;
  searchOpen: boolean;
  novelExportOpen: boolean;
}

const initialState: AppOverlayState = {
  mobileInspectorOpen: false,
  mobileChatMenuOpen: false,
  settingsOpen: false,
  settingsInitialTab: null,
  cardStudioId: null,
  worldbookOpen: false,
  worldbookInitialName: null,
  openingPicker: false,
  previewOpeningIndex: null,
  workbenchId: null,
  storyOpen: false,
  diceOpen: false,
  pluginSheetOpen: false,
  inspectorDialog: null,
  debugMessageId: null,
  reviewRecord: null,
  stageOpen: false,
  stageTab: 'session',
  immersed: false,
  galleryOpen: false,
  searchOpen: false,
  novelExportOpen: false,
};

type BooleanOverlayKey =
  | 'mobileInspectorOpen'
  | 'mobileChatMenuOpen'
  | 'storyOpen'
  | 'diceOpen'
  | 'pluginSheetOpen'
  | 'immersed'
  | 'galleryOpen'
  | 'searchOpen'
  | 'novelExportOpen';

type OverlayAction =
  | { type: 'OPEN_SETTINGS'; initialTab: MobileSettingsTab }
  | { type: 'CLOSE_SETTINGS' }
  | { type: 'OPEN_WORLDBOOKS'; bookName: string | null }
  | { type: 'CLOSE_WORLDBOOKS' }
  | { type: 'OPEN_OPENING_PICKER' }
  | { type: 'CLOSE_OPENING_PICKER' }
  | { type: 'SET_PREVIEW_OPENING_INDEX'; index: number | null }
  | { type: 'SET_CARD_STUDIO_ID'; id: string | null }
  | { type: 'SET_WORKBENCH_ID'; id: string | null }
  | { type: 'SET_INSPECTOR_DIALOG'; dialog: InspectorDialogTab | null }
  | { type: 'SET_DEBUG_MESSAGE_ID'; id: number | null }
  | { type: 'SET_REVIEW_RECORD'; record: ReviewRecord | null }
  | { type: 'OPEN_STAGE'; tab: StageTab }
  | { type: 'CLOSE_STAGE' }
  | { type: 'CLOSE_MOBILE_CHAT_OVERLAYS' }
  | { type: 'SET_BOOL'; key: BooleanOverlayKey; value: boolean }
  | { type: 'TOGGLE_BOOL'; key: BooleanOverlayKey };

function overlayReducer(state: AppOverlayState, action: OverlayAction): AppOverlayState {
  switch (action.type) {
    case 'OPEN_SETTINGS':
      return { ...state, settingsInitialTab: action.initialTab, settingsOpen: true };
    case 'CLOSE_SETTINGS':
      return { ...state, settingsOpen: false, settingsInitialTab: null };
    case 'OPEN_WORLDBOOKS':
      return { ...state, worldbookInitialName: action.bookName, worldbookOpen: true };
    case 'CLOSE_WORLDBOOKS':
      return { ...state, worldbookOpen: false, worldbookInitialName: null };
    case 'OPEN_OPENING_PICKER':
      return { ...state, previewOpeningIndex: null, openingPicker: true };
    case 'CLOSE_OPENING_PICKER':
      return { ...state, previewOpeningIndex: null, openingPicker: false };
    case 'SET_PREVIEW_OPENING_INDEX':
      return { ...state, previewOpeningIndex: action.index };
    case 'SET_CARD_STUDIO_ID':
      return { ...state, cardStudioId: action.id };
    case 'SET_WORKBENCH_ID':
      return { ...state, workbenchId: action.id };
    case 'SET_INSPECTOR_DIALOG':
      return { ...state, inspectorDialog: action.dialog };
    case 'SET_DEBUG_MESSAGE_ID':
      return { ...state, debugMessageId: action.id };
    case 'SET_REVIEW_RECORD':
      return { ...state, reviewRecord: action.record };
    case 'OPEN_STAGE':
      return { ...state, mobileChatMenuOpen: false, stageTab: action.tab, stageOpen: true };
    case 'CLOSE_STAGE':
      return { ...state, stageOpen: false };
    case 'CLOSE_MOBILE_CHAT_OVERLAYS':
      return { ...state, mobileChatMenuOpen: false, mobileInspectorOpen: false, stageOpen: false };
    case 'SET_BOOL':
      return state[action.key] === action.value ? state : { ...state, [action.key]: action.value };
    case 'TOGGLE_BOOL':
      return { ...state, [action.key]: !state[action.key] };
  }
}

export function useAppOverlays() {
  const [state, dispatch] = useReducer(overlayReducer, initialState);

  const openSettings = useCallback((initialTab: MobileSettingsTab = null) => {
    dispatch({ type: 'OPEN_SETTINGS', initialTab });
  }, []);
  const closeSettings = useCallback(() => dispatch({ type: 'CLOSE_SETTINGS' }), []);

  const openWorldbooks = useCallback((bookName: string | null = null) => {
    dispatch({ type: 'OPEN_WORLDBOOKS', bookName });
  }, []);
  const closeWorldbooks = useCallback(() => dispatch({ type: 'CLOSE_WORLDBOOKS' }), []);

  const openOpeningPicker = useCallback(() => dispatch({ type: 'OPEN_OPENING_PICKER' }), []);
  const closeOpeningPicker = useCallback(() => dispatch({ type: 'CLOSE_OPENING_PICKER' }), []);
  const setPreviewOpeningIndex = useCallback(
    (index: number | null) => dispatch({ type: 'SET_PREVIEW_OPENING_INDEX', index }),
    [],
  );

  const setCardStudioId = useCallback((id: string | null) => dispatch({ type: 'SET_CARD_STUDIO_ID', id }), []);
  const setWorkbenchId = useCallback((id: string | null) => dispatch({ type: 'SET_WORKBENCH_ID', id }), []);
  const setInspectorDialog = useCallback(
    (dialog: InspectorDialogTab | null) => dispatch({ type: 'SET_INSPECTOR_DIALOG', dialog }),
    [],
  );
  const setDebugMessageId = useCallback(
    (id: number | null) => dispatch({ type: 'SET_DEBUG_MESSAGE_ID', id }),
    [],
  );
  const setReviewRecord = useCallback(
    (record: ReviewRecord | null) => dispatch({ type: 'SET_REVIEW_RECORD', record }),
    [],
  );

  const openStage = useCallback((tab: StageTab = 'session') => dispatch({ type: 'OPEN_STAGE', tab }), []);
  const closeStage = useCallback(() => dispatch({ type: 'CLOSE_STAGE' }), []);
  const closeMobileChatOverlays = useCallback(() => dispatch({ type: 'CLOSE_MOBILE_CHAT_OVERLAYS' }), []);

  const setStoryOpen = useCallback((value: boolean) => dispatch({ type: 'SET_BOOL', key: 'storyOpen', value }), []);
  const setDiceOpen = useCallback((value: boolean) => dispatch({ type: 'SET_BOOL', key: 'diceOpen', value }), []);
  const setPluginSheetOpen = useCallback((value: boolean) => dispatch({ type: 'SET_BOOL', key: 'pluginSheetOpen', value }), []);
  const setMobileInspectorOpen = useCallback((value: boolean) => dispatch({ type: 'SET_BOOL', key: 'mobileInspectorOpen', value }), []);
  const setMobileChatMenuOpen = useCallback((value: boolean) => dispatch({ type: 'SET_BOOL', key: 'mobileChatMenuOpen', value }), []);
  const toggleMobileChatMenu = useCallback(() => dispatch({ type: 'TOGGLE_BOOL', key: 'mobileChatMenuOpen' }), []);
  const setImmersed = useCallback((value: boolean) => dispatch({ type: 'SET_BOOL', key: 'immersed', value }), []);
  const toggleImmersed = useCallback(() => dispatch({ type: 'TOGGLE_BOOL', key: 'immersed' }), []);
  const setGalleryOpen = useCallback((value: boolean) => dispatch({ type: 'SET_BOOL', key: 'galleryOpen', value }), []);
  const toggleGallery = useCallback(() => dispatch({ type: 'TOGGLE_BOOL', key: 'galleryOpen' }), []);
  const setSearchOpen = useCallback((value: boolean) => dispatch({ type: 'SET_BOOL', key: 'searchOpen', value }), []);
  const toggleSearch = useCallback(() => dispatch({ type: 'TOGGLE_BOOL', key: 'searchOpen' }), []);
  const setNovelExportOpen = useCallback((value: boolean) => dispatch({ type: 'SET_BOOL', key: 'novelExportOpen', value }), []);

  const anyBlockingOverlay =
    state.settingsOpen
    || state.mobileInspectorOpen
    || Boolean(state.cardStudioId)
    || Boolean(state.workbenchId)
    || state.storyOpen
    || state.diceOpen
    || state.pluginSheetOpen
    || state.novelExportOpen
    || Boolean(state.reviewRecord)
    || state.debugMessageId !== null
    || state.worldbookOpen
    || state.openingPicker;

  return useMemo(
    () => ({
      ...state,
      anyBlockingOverlay,
      openSettings,
      closeSettings,
      openWorldbooks,
      closeWorldbooks,
      openOpeningPicker,
      closeOpeningPicker,
      setPreviewOpeningIndex,
      setCardStudioId,
      setWorkbenchId,
      setInspectorDialog,
      setDebugMessageId,
      setReviewRecord,
      openStage,
      closeStage,
      closeMobileChatOverlays,
      setStoryOpen,
      setDiceOpen,
      setPluginSheetOpen,
      setMobileInspectorOpen,
      setMobileChatMenuOpen,
      toggleMobileChatMenu,
      setImmersed,
      toggleImmersed,
      setGalleryOpen,
      toggleGallery,
      setSearchOpen,
      toggleSearch,
      setNovelExportOpen,
    }),
    [
      state,
      anyBlockingOverlay,
      openSettings,
      closeSettings,
      openWorldbooks,
      closeWorldbooks,
      openOpeningPicker,
      closeOpeningPicker,
      setPreviewOpeningIndex,
      setCardStudioId,
      setWorkbenchId,
      setInspectorDialog,
      setDebugMessageId,
      setReviewRecord,
      openStage,
      closeStage,
      closeMobileChatOverlays,
      setStoryOpen,
      setDiceOpen,
      setPluginSheetOpen,
      setMobileInspectorOpen,
      setMobileChatMenuOpen,
      toggleMobileChatMenu,
      setImmersed,
      toggleImmersed,
      setGalleryOpen,
      toggleGallery,
      setSearchOpen,
      toggleSearch,
      setNovelExportOpen,
    ],
  );
}
