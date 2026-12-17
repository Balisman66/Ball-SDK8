export type AimOverlayStatus = {
  platformSupported: boolean;
  overlayPermissionGranted: boolean;
  overlayRunning: boolean;
  floatingControlVisible: boolean;
  screenCaptureRunning: boolean;
};

const unsupported = (): never => {
  throw new Error("طبقة التصويب متاحة في بناء Android أصلي فقط، وليست متاحة على الويب.");
};

export const getStatus = async (): Promise<AimOverlayStatus> => ({
  platformSupported: false,
  overlayPermissionGranted: false,
  overlayRunning: false,
  floatingControlVisible: false,
  screenCaptureRunning: false,
});
export const openOverlaySettings = async (): Promise<void> => unsupported();
export const startOverlay = async (): Promise<void> => unsupported();
export const minimizeOverlay = async (): Promise<void> => unsupported();
export const showOverlay = async (): Promise<void> => unsupported();
export const stopOverlay = async (): Promise<void> => unsupported();
export const requestScreenCapture = async (): Promise<boolean> => unsupported();
