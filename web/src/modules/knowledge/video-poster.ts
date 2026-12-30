// 编码格式与已发布的短视频接收约束一致。
const videoLimits = { seconds: 120, longEdge: 1280, shortEdge: 720 };

/** 只在编制人的浏览器解码本地文件，不生成外部链接。 */
export async function videoPoster(file: File): Promise<File> {
  const video = document.createElement("video");
  const url = URL.createObjectURL(file);
  video.muted = true;
  video.playsInline = true;
  try {
    await new Promise<void>((resolve, reject) => {
      video.onloadeddata = () => resolve();
      video.onerror = () => reject(new Error("无法解码视频，请使用 H.264 编码的 MP4 文件。"));
      video.preload = "auto";
      video.src = url;
    });
    const width = video.videoWidth;
    const height = video.videoHeight;
    if (!Number.isFinite(video.duration) || video.duration > videoLimits.seconds || !width || !height ||
        Math.max(width, height) > videoLimits.longEdge || Math.min(width, height) > videoLimits.shortEdge) {
      throw new Error("短视频应为 720p 以内的 H.264 MP4，时长不超过 2 分钟。");
    }
    const canvas = document.createElement("canvas");
    const scale = Math.min(1, 640 / Math.max(width, height));
    canvas.width = Math.max(1, Math.round(width * scale));
    canvas.height = Math.max(1, Math.round(height * scale));
    const context = canvas.getContext("2d");
    if (!context) throw new Error("无法提取封面，请重新选择文件。");
    context.drawImage(video, 0, 0, canvas.width, canvas.height);
    const poster = await new Promise<Blob | null>(resolve => canvas.toBlob(resolve, "image/jpeg", 0.85));
    if (!poster) throw new Error("无法生成封面，请重新选择文件。");
    return new File([poster], "cover.jpg", { type: "image/jpeg" });
  } finally {
    video.removeAttribute("src");
    video.load();
    URL.revokeObjectURL(url);
  }
}
