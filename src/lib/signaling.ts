/**
 * Port of Signaling.kt: connects to wss://0.peerjs.com for P2P WebRTC call signaling.
 */
export interface SignalingListener {
  onOnline: (online: boolean) => void;
  onMessage: (type: string, src: string, payload: Record<string, unknown>) => void;
}

export class Signaling {
  private myId: string;
  private listener: SignalingListener;
  private ws: WebSocket | null = null;
  private stopped = true;
  public online = false;
  private generation = 0;
  private heartbeatTimer: number | null = null;
  private reconnectTimer: number | null = null;

  constructor(myId: string, listener: SignalingListener) {
    this.myId = myId;
    this.listener = listener;
  }

  connect(): void {
    this.stopped = false;
    this.open();
  }

  private open(): void {
    if (this.stopped) return;
    const gen = ++this.generation;
    if (this.ws) {
      try {
        this.ws.close();
      } catch {
        // ignore
      }
      this.ws = null;
    }
    const token = Math.random().toString(36).slice(2, 14);
    const url = `wss://0.peerjs.com/peerjs?key=peerjs&id=${encodeURIComponent(this.myId)}&token=${token}&version=1.5.4`;

    const sock = new WebSocket(url);
    this.ws = sock;

    sock.onmessage = (ev) => {
      if (gen !== this.generation) return;
      if (typeof ev.data === "string") this.handle(ev.data);
    };
    sock.onerror = () => {
      if (gen !== this.generation) return;
      this.lost();
    };
    sock.onclose = () => {
      if (gen !== this.generation) return;
      this.lost();
    };
  }

  private handle(text: string): void {
    let o: Record<string, unknown>;
    try {
      o = JSON.parse(text) as Record<string, unknown>;
    } catch {
      return;
    }
    const type = String(o.type || "");
    if (type === "OPEN") {
      this.online = true;
      this.listener.onOnline(true);
      this.clearHeartbeat();
      this.heartbeatTimer = window.setInterval(() => {
        if (!this.stopped && this.ws?.readyState === WebSocket.OPEN) {
          this.ws.send(JSON.stringify({ type: "HEARTBEAT" }));
        }
      }, 5000);
    } else if (type === "ID-TAKEN") {
      try {
        this.ws?.close();
      } catch {
        // ignore
      }
      this.lost();
    } else if (type === "HEARTBEAT" || type === "ERROR") {
      // ignore
    } else {
      const src = String(o.src || "");
      const payload =
        o.payload && typeof o.payload === "object"
          ? (o.payload as Record<string, unknown>)
          : {};
      this.listener.onMessage(type, src, payload);
    }
  }

  private lost(): void {
    const was = this.online;
    this.online = false;
    this.clearHeartbeat();
    if (was) this.listener.onOnline(false);
    if (!this.stopped && this.reconnectTimer === null) {
      this.reconnectTimer = window.setTimeout(() => {
        this.reconnectTimer = null;
        if (!this.stopped && !this.online) this.open();
      }, 4000);
    }
  }

  send(type: string, dst: string, payload: Record<string, unknown>): boolean {
    if (!this.ws || this.ws.readyState !== WebSocket.OPEN) return false;
    this.ws.send(JSON.stringify({ type, dst, payload }));
    return true;
  }

  private clearHeartbeat(): void {
    if (this.heartbeatTimer !== null) {
      clearInterval(this.heartbeatTimer);
      this.heartbeatTimer = null;
    }
  }

  close(): void {
    this.stopped = true;
    this.generation++;
    this.clearHeartbeat();
    if (this.reconnectTimer !== null) {
      clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }
    if (this.ws) {
      try {
        this.ws.close(1000);
      } catch {
        // ignore
      }
      this.ws = null;
    }
    this.online = false;
  }
}
