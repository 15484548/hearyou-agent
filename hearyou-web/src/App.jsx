import React, { useEffect, useRef, useState } from 'react';
import { MediaPipeBlendshapeTracker } from './vision/mediapipeBlendshapeTracker.js';

const INITIAL_MESSAGES = [
  {
    id: 'welcome',
    role: 'assistant',
    content: '你好，我是 HearYou。这里是一个安静、私密的倾诉空间——无论是学业压力、失眠焦虑，还是单纯想聊聊天，我都在这里听你说。',
    meta: null
  }
];

export default function App() {
  const [messages, setMessages] = useState(INITIAL_MESSAGES);
  const [input, setInput] = useState('');
  const [streaming, setStreaming] = useState(false);
  const [visionEnabled, setVisionEnabled] = useState(false);
  const [visualScore, setVisualScore] = useState(0);
  const [showCrisisModal, setShowCrisisModal] = useState(false);
  const [authToken, setAuthToken] = useState('');

  const sessionIdRef = useRef(`sess-${Date.now()}`);
  const videoRef = useRef(null);
  const audioInputRef = useRef(null);
  const trackerRef = useRef(null);
  const rafRef = useRef(null);
  const bottomRef = useRef(null);

  useEffect(() => {
    bottomRef.current?.scrollIntoView({ behavior: 'smooth' });
  }, [messages]);

  useEffect(() => {
    fetch('/api/v1/auth/token', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ userId: 1001 })
    })
      .then((r) => r.json())
      .then((d) => { if (d?.token) setAuthToken(d.token); })
      .catch(() => {});
    return () => stopVision();
  }, []);

  async function handleAudioUpload(e) {
    const file = e.target.files?.[0];
    if (!file) return;
    const form = new FormData();
    form.append('file', file);
    try {
      const resp = await fetch('/api/v1/audio/transcribe', {
        method: 'POST',
        headers: authToken ? { Authorization: `Bearer ${authToken}` } : {},
        body: form
      });
      const data = await resp.json();
      if (data?.text) {
        setInput((prev) => (prev ? `${prev} ${data.text}` : data.text));
      } else {
        alert('语音转写服务未配置 Key，已自动降级为纯文本输入。');
      }
    } catch {
      alert('语音上传失败，请确认后端已启动。');
    } finally {
      e.target.value = '';
    }
  }

  async function toggleVision() {
    if (visionEnabled) {
      stopVision();
      return;
    }
    try {
      const stream = await navigator.mediaDevices.getUserMedia({ video: { width: 320, height: 240 } });
      if (videoRef.current) {
        videoRef.current.srcObject = stream;
        await videoRef.current.play();
      }
      const tracker = new MediaPipeBlendshapeTracker({ windowMs: 10_000, minSustainedFrames: 5 });
      await tracker.init();
      trackerRef.current = tracker;
      setVisionEnabled(true);

      let lastSampleMs = 0;
      const loop = (now) => {
        if (now - lastSampleMs >= 500 && videoRef.current && trackerRef.current) {
          trackerRef.current.processVideoFrame(videoRef.current, now);
          setVisualScore(trackerRef.current.getSmoothedPreviewScore());
          lastSampleMs = now;
        }
        rafRef.current = requestAnimationFrame(loop);
      };
      rafRef.current = requestAnimationFrame(loop);
    } catch (err) {
      alert('无法开启端侧摄像头感知，将保持纯文本对话模式。');
    }
  }

  function stopVision() {
    if (rafRef.current) cancelAnimationFrame(rafRef.current);
    if (videoRef.current?.srcObject) {
      videoRef.current.srcObject.getTracks().forEach((t) => t.stop());
      videoRef.current.srcObject = null;
    }
    trackerRef.current?.dispose();
    trackerRef.current = null;
    setVisionEnabled(false);
    setVisualScore(0);
  }

  async function sendMessage(e) {
    e.preventDefault();
    const text = input.trim();
    if (!text || streaming) return;

    const userMsg = { id: `u-${Date.now()}`, role: 'user', content: text };
    const assistantId = `a-${Date.now() + 1}`;
    setMessages((prev) => [...prev, userMsg, { id: assistantId, role: 'assistant', content: '', meta: null }]);
    setInput('');
    setStreaming(true);

    const visualWindowScores = trackerRef.current ? trackerRef.current.getDesensitizedWindowScores() : [];

    try {
      const resp = await fetch('/api/v1/chat/stream', {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          ...(authToken ? { Authorization: `Bearer ${authToken}` } : {})
        },
        body: JSON.stringify({
          sessionId: sessionIdRef.current,
          sessionOwnerId: 1001,
          message: text,
          audioRiskScore: null,
          visualWindowScores
        })
      });

      if (!resp.ok || !resp.body) {
        throw new Error(`HTTP ${resp.status}`);
      }

      const reader = resp.body.getReader();
      const decoder = new TextDecoder('utf-8');
      let buffer = '';
      let currentEvent = 'token';

      while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        buffer += decoder.decode(value, { stream: true });
        const lines = buffer.split('\n');
        buffer = lines.pop() || '';

        for (const line of lines) {
          if (line.startsWith('event:')) {
            currentEvent = line.slice(6).trim();
          } else if (line.startsWith('data:')) {
            const payload = line.slice(5).trim();
            if (currentEvent === 'meta') {
              try {
                const meta = JSON.parse(payload);
                if (meta.intent === 'RISK') setShowCrisisModal(true);
                setMessages((prev) => prev.map((m) => (m.id === assistantId ? { ...m, meta } : m)));
              } catch { /* ignore malformed meta */ }
            } else {
              setMessages((prev) =>
                prev.map((m) => (m.id === assistantId ? { ...m, content: m.content + payload } : m))
              );
            }
          }
        }
      }
    } catch (err) {
      setMessages((prev) =>
        prev.map((m) =>
          m.id === assistantId
            ? { ...m, content: '连接后端服务失败，请确认 hearyou-backend 已在 8080 端口启动。' }
            : m
        )
      );
    } finally {
      setStreaming(false);
    }
  }

  return (
    <div className="app-shell">
      <header className="top-bar">
        <div className="brand">
          <span className="dot" />
          <h1>HearYou · 听见你</h1>
          <span className="pill">端侧隐私保护 · 加密归档</span>
        </div>
        <div className="controls">
          <button type="button" className={`vision-btn ${visionEnabled ? 'active' : ''}`} onClick={toggleVision}>
            {visionEnabled ? `端侧视觉感知中 (${visualScore.toFixed(1)}/4.0 · 原图不出本地)` : '开启端侧情绪感知'}
          </button>
        </div>
      </header>

      <video ref={videoRef} className="hidden-video" muted playsInline />

      <main className="chat-stream">
        {messages.map((msg) => (
          <div key={msg.id} className={`bubble-row ${msg.role}`}>
            <div className="bubble">
              <div className="text">{msg.content || (streaming ? '正在倾听...' : '')}</div>
              {msg.meta && (
                <div className="meta-bar">
                  <span>意图: {msg.meta.intent}</span>
                  <span>缓存命中: {msg.meta.cacheHit ? '是' : '否'}</span>
                  <span>TTFT: {msg.meta.ttftMs}ms</span>
                </div>
              )}
            </div>
          </div>
        ))}
        <div ref={bottomRef} />
      </main>

      <form className="composer" onSubmit={sendMessage}>
        <input
          ref={audioInputRef}
          type="file"
          accept=".mp3,audio/mpeg"
          style={{ display: 'none' }}
          onChange={handleAudioUpload}
        />
        <button
          type="button"
          className="vision-btn"
          onClick={() => audioInputRef.current?.click()}
          disabled={streaming}
          title="上传 .mp3 语音转写"
        >
          语音(.mp3)
        </button>
        <input
          type="text"
          value={input}
          onChange={(e) => setInput(e.target.value)}
          placeholder="说说你今天的心情，或者任何困扰你的事..."
          disabled={streaming}
        />
        <button type="submit" disabled={streaming || !input.trim()}>
          {streaming ? '回复中' : '发送'}
        </button>
      </form>

      {showCrisisModal && (
        <div className="modal-backdrop" onClick={() => setShowCrisisModal(false)}>
          <div className="modal-card" onClick={(e) => e.stopPropagation()}>
            <h2>你并不是一个人，请立刻联系专业支持</h2>
            <p>系统检测到你当前可能正处于极度痛苦中，已同步触发值班守护机制。请优先拨打以下 24 小时免费援助热线：</p>
            <ul>
              <li><strong>全国统一心理援助热线</strong>：12356</li>
              <li><strong>希望24生命危机热线</strong>：400-161-9995</li>
              <li><strong>紧急医疗与报警</strong>：120 / 110</li>
            </ul>
            <button type="button" onClick={() => setShowCrisisModal(false)}>我知道了</button>
          </div>
        </div>
      )}
    </div>
  );
}
