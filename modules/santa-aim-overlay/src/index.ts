import { requireNativeModule } from "expo-modules-core";

export type AimOverlayStatus = {
  platformSupported: boolean;
  overlayPermissionGranted: boolean;
  overlayRunning: boolean;
  floatingControlVisible: boolean;
  screenCaptureRunning: boolean;
};

type SantaAimOverlayNativeModule = {
  getStatus(): Promise<AimOverlayStatus>;
  openOverlaySettings(): Promise<void>;
  startOverlay(): Promise<void>;
  minimizeOverlay(): Promise<void>;
  showOverlay(): Promise<void>;
  stopOverlay(): Promise<void>;
  requestScreenCapture(): Promise<boolean>;
};

const nativeModule = requireNativeModule<SantaAimOverlayNativeModule>("SantaAimOverlay");

export const getStatus = () => nativeModule.getStatus();
export const openOverlaySettings = () => nativeModule.openOverlaySettings();
export const startOverlay = () => nativeModule.startOverlay();
export const minimizeOverlay = () => nativeModule.minimizeOverlay();
export const showOverlay = () => nativeModule.showOverlay();
export const stopOverlay = () => nativeModule.stopOverlay();
export const requestScreenCapture = () => nativeModule.requestScreenCapture();
