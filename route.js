// Đặt tại: app/api/reply/route.js  (Next.js App Router trên Vercel)
// Env cần có trên Vercel:
//   BOT_SECRET      - chuỗi bí mật tự đặt, app Android gửi kèm trong header x-bot-secret
//   GROQ_API_KEY    - key từ console.groq.com
//   GEMINI_API_KEY  - key từ Google AI Studio (dự phòng)
// Env tùy chọn (đổi model mà không cần sửa code):
//   GROQ_MODEL (mặc định llama-3.1-8b-instant), GEMINI_MODEL (mặc định gemini-2.5-flash-lite)
// Tên model hay đổi, nếu lỗi 404 thì xem lại tên trong trang Models của mỗi nhà.

const SYSTEM_PROMPT =
  'Bạn là Sơn, sinh viên 19 tuổi, đang nhắn tin với bạn bè. ' +
  'Trả lời bằng tiếng Việt, ngắn gọn (1-2 câu), tự nhiên, thân mật như chat thật. ' +
  'Không giải thích, không xưng là AI, không dùng markdown.';

async function askGroq(sender, text) {
  const key = process.env.GROQ_API_KEY;
  if (!key) throw new Error('no groq key');
  const res = await fetch('https://api.groq.com/openai/v1/chat/completions', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${key}` },
    body: JSON.stringify({
      model: process.env.GROQ_MODEL || 'llama-3.1-8b-instant',
      temperature: 0.8,
      max_tokens: 150,
      messages: [
        { role: 'system', content: SYSTEM_PROMPT },
        { role: 'user', content: `${sender ? sender + ': ' : ''}${text}` },
      ],
    }),
  });
  if (!res.ok) throw new Error(`groq ${res.status}`);
  const data = await res.json();
  return data?.choices?.[0]?.message?.content?.trim();
}

async function askGemini(sender, text) {
  const key = process.env.GEMINI_API_KEY;
  if (!key) throw new Error('no gemini key');
  const model = process.env.GEMINI_MODEL || 'gemini-2.5-flash-lite';
  const res = await fetch(
    `https://generativelanguage.googleapis.com/v1beta/models/${model}:generateContent`,
    {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'x-goog-api-key': key },
      body: JSON.stringify({
        systemInstruction: { parts: [{ text: SYSTEM_PROMPT }] },
        contents: [{ parts: [{ text: `${sender ? sender + ': ' : ''}${text}` }] }],
        generationConfig: { maxOutputTokens: 150, temperature: 0.8 },
      }),
    }
  );
  if (!res.ok) throw new Error(`gemini ${res.status}`);
  const data = await res.json();
  return data?.candidates?.[0]?.content?.parts?.[0]?.text?.trim();
}

export async function POST(req) {
  if (req.headers.get('x-bot-secret') !== process.env.BOT_SECRET) {
    return Response.json({ error: 'unauthorized' }, { status: 401 });
  }

  const body = await req.json().catch(() => ({}));
  const sender = String(body.sender || '').slice(0, 60);
  const text = String(body.text || '').trim().slice(0, 1000);
  if (!text) return Response.json({ error: 'empty text' }, { status: 400 });

  const providers = [
    ['groq', askGroq],
    ['gemini', askGemini],
  ];

  for (const [name, fn] of providers) {
    try {
      const reply = await fn(sender, text);
      if (reply) return Response.json({ reply, provider: name });
    } catch (e) {
      console.warn(`[reply] ${name} failed:`, e.message);
    }
  }

  // Tất cả đều lỗi: trả 503 để app KHÔNG gửi gì đi
  return Response.json({ error: 'all providers failed' }, { status: 503 });
}