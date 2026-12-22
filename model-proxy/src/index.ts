export interface Env {
  HF_TOKEN?: string;
  MOSSY_MODELS_API?: string;
  MODEL_API_LIMITER: { limit(input: { key: string; delta?: number }): Promise<{ success: boolean }> };
}

const cors = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type, Authorization, X-Turnstile-Token, cf-turnstile-response",
  "Access-Control-Max-Age": "86400"
};

function json(data: unknown, status = 200) {
  return new Response(JSON.stringify(data), { status, headers: { ...cors, "Content-Type": "application/json" } });
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    if (request.method === "OPTIONS") return new Response(null, { headers: cors });
    const url = new URL(request.url);
    if (url.pathname === "/health") return json({ ok: true, service: "67_phone-model-proxy", providers: { huggingface: !!env.HF_TOKEN, mossymodels: !!env.MOSSY_MODELS_API } });
    if (!["GET", "POST"].includes(request.method)) return json({ error: "Method not allowed" }, 405);
    if (url.pathname.startsWith("/hf/") || url.pathname.startsWith("/mossy/")) {
      const ip = request.headers.get("CF-Connecting-IP") || "unknown";
      const delta = url.pathname.includes("/resolve/") || url.pathname.endsWith("/download") ? 4 : 1;
      const allowed = await env.MODEL_API_LIMITER.limit({ key: ip, delta });
      if (!allowed.success) return json({ error: "Rate limit exceeded. Try again in about one minute." }, 429);
    }

    if (url.pathname.startsWith("/hf/")) {
      if (!env.HF_TOKEN) return json({ error: "Hugging Face server token is not configured" }, 503);
      const path = url.pathname.slice(4);
      if (!/^(api\/models(?:\/|$)|[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+\/resolve\/)/.test(path)) return json({ error: "Unsupported Hugging Face path" }, 400);
      const upstream = new URL("https://huggingface.co/" + path);
      url.searchParams.forEach((v, k) => upstream.searchParams.set(k, v));
      const headers = new Headers({ "Authorization": "Bearer " + env.HF_TOKEN, "User-Agent": "67_phone-model-proxy/1.0" });
      const accept = request.headers.get("Accept");
      if (accept) headers.set("Accept", accept);
      const response = await fetch(upstream, { method: request.method, headers, body: request.method === "POST" ? request.body : undefined, redirect: "follow" });
      const outHeaders = new Headers(cors);
      for (const key of ["Content-Type", "Content-Length", "ETag", "X-Repo-Commit", "X-Linked-Size", "X-Linked-ETag"]) {
        const value = response.headers.get(key); if (value) outHeaders.set(key, value);
      }
      return new Response(response.body, { status: response.status, headers: outHeaders });
    }

    if (url.pathname.startsWith("/mossy/")) {
      if (!env.MOSSY_MODELS_API) return json({ error: "MossyModels server API key is not configured" }, 503);
      const path = url.pathname.slice("/mossy/".length);
      if (!/^models(?:\/|$)/.test(path)) return json({ error: "Unsupported MossyModels API path" }, 400);
      const upstream = new URL("https://dev.mossymodels.com/v1/" + path);
      url.searchParams.forEach((v, k) => upstream.searchParams.set(k, v));
      const headers = new Headers({ "X-API-Key": env.MOSSY_MODELS_API, "Accept": request.headers.get("Accept") || "application/json" });
      for (const name of ["Content-Type", "X-Turnstile-Token", "cf-turnstile-response"]) {
        const value = request.headers.get(name); if (value) headers.set(name, value);
      }
      const response = await fetch(upstream, { method: request.method, headers, body: request.method === "POST" ? request.body : undefined, redirect: "manual" });
      const outHeaders = new Headers(cors);
      const type = response.headers.get("Content-Type"); if (type) outHeaders.set("Content-Type", type);
      return new Response(response.body, { status: response.status, headers: outHeaders });
    }
    return json({ error: "Not found" }, 404);
  }
};
