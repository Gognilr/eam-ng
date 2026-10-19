import { afterEach, describe, expect, it, vi } from "vitest";
import {
  clearFeedbackContext,
  feedbackContext,
  beginFeedback,
} from "@/modules/ops/feedback-context";

describe("feedback context", () => {
  afterEach(() => {
    clearFeedbackContext();
    vi.unstubAllGlobals();
  });
  it("preserves only the original pathname when capture is unavailable", async () => {
    await beginFeedback("/search?q=controlled#section");
    expect(feedbackContext.value?.route).toBe("/search");
    expect(feedbackContext.value?.appVersion).toBe(__APP_VERSION__);
    expect(feedbackContext.value?.screenshot).toBeUndefined();
    clearFeedbackContext();
    expect(feedbackContext.value).toBeUndefined();
  });
  it("clears the queued screenshot context on session expiry", async () => {
    await beginFeedback("/search");
    expect(feedbackContext.value).toBeDefined();
    window.dispatchEvent(new Event("eam:unauthorized"));
    expect(feedbackContext.value).toBeUndefined();
  });
  it("rejects a foreign tab and closes every capture track", async () => {
    const stop = vi.fn();
    const track = {
      getSettings: () => ({ displaySurface: "browser" }),
      getCaptureHandle: () => ({ origin: "https://invalid.example", handle: "other" }),
      stop,
    };
    const devices = {
      setCaptureHandleConfig: vi.fn(),
      getDisplayMedia: vi
        .fn()
        .mockResolvedValue({ getTracks: () => [track], getVideoTracks: () => [track] }),
    };
    vi.stubGlobal("navigator", { mediaDevices: devices });
    await beginFeedback("/imports");
    expect(stop).toHaveBeenCalledTimes(1);
    expect(devices.setCaptureHandleConfig).toHaveBeenLastCalledWith({
      handle: "",
      exposeOrigin: false,
      permittedOrigins: [],
    });
    expect(feedbackContext.value?.screenshot).toBeUndefined();
  });
});
