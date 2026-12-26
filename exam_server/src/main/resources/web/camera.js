/* Giám sát camera cho trang thí sinh: mở camera, nhận diện khuôn mặt NGAY TRONG trình duyệt (MediaPipe) và gửi ảnh nhỏ
   khi giám thị đang xem. Không ghi hình, không lưu ảnh. */
import { FaceLandmarker, FilesetResolver } from '/vendor/mediapipe/vision_bundle.mjs';

const DETECT_MS = 500;
/* Phải kéo dài liên tục mới tính, để cúi xuống nháp hay quay mặt thoáng qua không bị báo */
const HOLD_MS = { NO_FACE: 4000, MULTI_FACE: 2000, LOOK_AWAY: 4000 };
const MAX_YAW = 35, MAX_PITCH = 30;            // độ
const FRAME_W = 320, FRAME_H = 240;

/** Góc quay đầu (độ) từ ma trận biến đổi 4x4 (xếp theo cột) của MediaPipe. */
export function headAngles(m) {
  const deg = 180 / Math.PI;
  return { yaw: Math.atan2(m[8], m[10]) * deg, pitch: Math.asin(Math.max(-1, Math.min(1, -m[9]))) * deg };
}

/** Kết luận cho một khung hình: null = bình thường. */
export function classify(result) {
  const n = result.faceLandmarks.length;
  if (n === 0) return 'NO_FACE';
  if (n > 1) return 'MULTI_FACE';
  const mat = result.facialTransformationMatrixes[0];
  if (!mat) return null;
  const { yaw, pitch } = headAngles(mat.data);
  return Math.abs(yaw) > MAX_YAW || Math.abs(pitch) > MAX_PITCH ? 'LOOK_AWAY' : null;
}

export class ExamCamera {
  /** cb: { onStatus(on), onAlert(kind), onFrame(base64) } */
  constructor(video, cb) {
    this.video = video; this.cb = cb; this.stream = null; this.on = false;
    this.landmarker = null; this.detecting = false; this.current = null; this.since = 0; this.reported = false;
    this.canvas = document.createElement('canvas'); this.canvas.width = FRAME_W; this.canvas.height = FRAME_H;
  }

  async start() {
    if (this.on) return;
    if (!navigator.mediaDevices) throw new Error('Trình duyệt chỉ cho dùng camera khi trang chạy bằng HTTPS.');
    try {
      this.stream = await navigator.mediaDevices.getUserMedia({ video: { width: 640, height: 480, facingMode: 'user' }, audio: false });
    } catch (e) {
      throw new Error(e.name === 'NotAllowedError' ? 'Bạn chưa cho phép dùng camera. Bấm biểu tượng camera trên thanh địa chỉ để cho phép.'
        : e.name === 'NotFoundError' ? 'Không tìm thấy camera trên máy này.'
        : 'Không mở được camera (có thể ứng dụng khác đang dùng).');
    }
    this.stream.getVideoTracks()[0].onended = () => this.stop();
    this.video.srcObject = this.stream;
    await this.video.play();
    this.on = true; this.cb.onStatus(true);
    this.detectTimer = setInterval(() => this.detect(), DETECT_MS);
    this.loadModel();
  }

  stop() {
    if (!this.on) return;
    this.on = false;
    clearInterval(this.detectTimer); clearInterval(this.frameTimer);
    this.stream.getTracks().forEach(t => t.stop());
    this.video.srcObject = null;
    this.cb.onStatus(false);
  }

  async loadModel() {
    if (this.landmarker || this.loading) return;
    this.loading = true;
    try {
      const files = await FilesetResolver.forVisionTasks('/vendor/mediapipe/wasm');
      this.landmarker = await FaceLandmarker.createFromOptions(files, {
        baseOptions: { modelAssetPath: '/vendor/mediapipe/face_landmarker.task', delegate: 'CPU' },
        runningMode: 'VIDEO', numFaces: 3, outputFacialTransformationMatrixes: true,
      });
    } catch (e) {
      console.warn('Không tải được bộ nhận diện khuôn mặt, giám thị vẫn xem được ảnh camera:', e);
    } finally { this.loading = false; }
  }

  detect() {
    if (!this.landmarker || this.video.readyState < 2) return;
    let kind;
    try { kind = classify(this.landmarker.detectForVideo(this.video, performance.now())); } catch (e) { return; }
    const now = Date.now();
    if (kind !== this.current) { this.current = kind; this.since = now; this.reported = false; }
    if (kind && !this.reported && now - this.since >= HOLD_MS[kind]) { this.reported = true; this.cb.onAlert(kind); }
  }

  /** Server báo nhịp gửi ảnh; 0 = không ai xem nên không gửi. */
  setRate(ms) {
    clearInterval(this.frameTimer);
    if (ms > 0 && this.on) { this.sendFrame(); this.frameTimer = setInterval(() => this.sendFrame(), ms); }
  }

  sendFrame() {
    if (!this.on || this.video.readyState < 2) return;
    this.canvas.getContext('2d').drawImage(this.video, 0, 0, FRAME_W, FRAME_H);
    this.cb.onFrame(this.canvas.toDataURL('image/jpeg', 0.55).split(',')[1]);
  }
}
