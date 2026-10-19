import { shallowRef } from "vue";
import { recentActions } from "@/api/recent-actions";

type Context = {
  route: string;
  appVersion: string;
  clientLog: ReturnType<typeof recentActions>;
  screenshot?: File;
};
type CaptureDevices = MediaDevices & {
  setCaptureHandleConfig?: (config: {
    handle: string;
    exposeOrigin: boolean;
    permittedOrigins: string[];
  }) => void;
};
type CaptureTrack = MediaStreamTrack & {
  getCaptureHandle?: () => { origin?: string; handle?: string } | null;
};
export const feedbackContext = shallowRef<Context>();
export function clearFeedbackContext(): void {
  feedbackContext.value = undefined;
}
window.addEventListener("eam:unauthorized", clearFeedbackContext);

export async function beginFeedback(route: string): Promise<void> {
  const context: Context = {
    route: route.split(/[?#]/)[0] ?? "/",
    appVersion: __APP_VERSION__,
    clientLog: recentActions(),
  };
  feedbackContext.value = context;
  const devices = navigator.mediaDevices as CaptureDevices | undefined;
  if (!devices?.getDisplayMedia || !devices.setCaptureHandleConfig) return;
  const handle = crypto.randomUUID();
  let stream: MediaStream | undefined;
  let video: HTMLVideoElement | undefined;
  try {
    devices.setCaptureHandleConfig({
      handle,
      exposeOrigin: true,
      permittedOrigins: [window.location.origin],
    });
    stream = await devices.getDisplayMedia({ video: { displaySurface: "browser" }, audio: false });
    const track = stream.getVideoTracks()[0] as CaptureTrack | undefined;
    const capture = track?.getCaptureHandle?.();
    if (
      track?.getSettings().displaySurface !== "browser" ||
      capture?.origin !== window.location.origin ||
      capture.handle !== handle
    )
      return;
    video = document.createElement("video");
    video.muted = true;
    video.srcObject = stream;
    await video.play();
    const canvas = document.createElement("canvas");
    canvas.width = video.videoWidth;
    canvas.height = video.videoHeight;
    if (!canvas.width || !canvas.height) return;
    const drawing = canvas.getContext("2d");
    if (!drawing) return;
    drawing.drawImage(video, 0, 0);
    const blob = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, "image/png"));
    if (blob && feedbackContext.value === context)
      feedbackContext.value = {
        ...context,
        screenshot: new File([blob], "feedback.png", { type: "image/png" }),
      };
  } catch {
    // 截图取消或不受支持时仍保留文字反馈上下文。
  } finally {
    stream?.getTracks().forEach((track) => track.stop());
    if (video) {
      video.pause();
      video.srcObject = null;
    }
    try {
      devices.setCaptureHandleConfig({ handle: "", exposeOrigin: false, permittedOrigins: [] });
    } catch {
      /* 未启动的捕获不阻止文字反馈。 */
    }
  }
}
