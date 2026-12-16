#!/usr/bin/env node
'use strict';

const http = require('http');
const https = require('https');
const crypto = require('crypto');
const fs = require('fs');
const path = require('path');
const { URL } = require('url');

// 默认仅本机；局域网访问请设置 MODEL_COMPARE_HOST=0.0.0.0（该工具无登录保护，仅在可信内网使用）
const HOST = process.env.MODEL_COMPARE_HOST || '127.0.0.1';
const PORT = Number(process.env.MODEL_COMPARE_PORT || 5199);
const INDEX_HTML_PATH = path.join(__dirname, 'index.html');

// 本机排查用：把源数据与回放请求/响应落盘到被 Git 忽略的 .debug 目录（含脱敏后的请求，不含 AK/SK）
let debugSeq = 0;
function dumpDebug(name, data) {
  try {
    const dir = path.join(__dirname, '.debug');
    fs.mkdirSync(dir, { recursive: true });
    debugSeq += 1;
    const safe = String(name).replace(/[^\w.-]/g, '_').slice(0, 60);
    fs.writeFileSync(path.join(dir, `${Date.now()}-${debugSeq}-${safe}.json`), JSON.stringify(data, null, 2));
  } catch (_) { /* ignore */ }
}

function sendJson(res, statusCode, payload) {
  const body = JSON.stringify(payload);
  res.writeHead(statusCode, {
    'Content-Type': 'application/json; charset=utf-8',
    'Cache-Control': 'no-store'
  });
  res.end(body);
}

function readJsonBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let total = 0;
    req.on('data', chunk => {
      total += chunk.length;
      if (total > 15 * 1024 * 1024) {
        reject(new Error('请求体超过 15MB 上限'));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', () => {
      const raw = Buffer.concat(chunks).toString('utf8').trim();
      if (!raw) {
        resolve({});
        return;
      }
      try {
        resolve(JSON.parse(raw));
      } catch (err) {
        reject(new Error('请求体不是合法 JSON'));
      }
    });
    req.on('error', reject);
  });
}

function normalizeBaseUrl(raw) {
  const value = String(raw || '').trim().replace(/\/+$/, '');
  if (!value) {
    throw new Error('请填写数据源服务地址');
  }
  const parsed = new URL(value);
  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
    throw new Error('仅支持 http:// 或 https:// 地址');
  }
  return value;
}

function httpRequest(targetUrl, options = {}) {
  return new Promise((resolve, reject) => {
    const parsed = new URL(targetUrl);
    const transport = parsed.protocol === 'https:' ? https : http;
    const req = transport.request(
      {
        protocol: parsed.protocol,
        hostname: parsed.hostname,
        port: parsed.port || (parsed.protocol === 'https:' ? 443 : 80),
        path: parsed.pathname + parsed.search,
        method: options.method || 'GET',
        headers: options.headers || {},
        timeout: options.timeoutMs || 30000
      },
      res => {
        const chunks = [];
        res.on('data', chunk => chunks.push(chunk));
        res.on('end', () => {
          resolve({
            statusCode: res.statusCode || 0,
            headers: res.headers,
            body: Buffer.concat(chunks).toString('utf8')
          });
        });
      }
    );
    req.on('timeout', () => {
      req.destroy(new Error('上游请求超时'));
    });
    req.on('error', reject);
    if (options.body) {
      req.write(options.body);
    }
    req.end();
  });
}

function percentEncode(value) {
  return encodeURIComponent(String(value))
    .replace(/[!'()*]/g, ch => '%' + ch.charCodeAt(0).toString(16).toUpperCase())
    .replace(/%7E/g, '~');
}

function computeAntSignature(params, secretKey) {
  const entries = Object.entries(params)
    .filter(([k, v]) => k && k !== 'sign' && v !== undefined && v !== null && String(v) !== '')
    .sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0));
  const canonical = entries.map(([k, v]) => `${percentEncode(k)}=${percentEncode(v)}`).join('&');
  return crypto.createHmac('sha1', secretKey).update(canonical, 'utf8').digest('base64');
}

function maskPiiText(text, patientName) {
  if (typeof text !== 'string' || !text) {
    return text;
  }
  let masked = text;
  if (patientName && typeof patientName === 'string' && patientName.trim().length >= 2) {
    const escaped = patientName.trim().replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
    masked = masked.replace(new RegExp(escaped, 'g'), '[患者姓名]');
  }
  // 18位身份证号
  masked = masked.replace(/\b\d{17}[\dXx]\b/g, '[身份证号]');
  // 11位大陆手机号
  masked = masked.replace(/(?<!\d)1[3-9]\d{9}(?!\d)/g, '[手机号]');
  // 固定电话
  masked = masked.replace(/(?<!\d)0\d{2,3}-?\d{7,8}(?!\d)/g, '[联系电话]');
  return masked;
}

function maskMessages(messages, patientName, enabled) {
  if (!enabled || !Array.isArray(messages)) {
    return messages;
  }
  return messages.map(msg => ({
    ...msg,
    content: typeof msg.content === 'string' ? maskPiiText(msg.content, patientName) : msg.content
  }));
}

function tryParseJson(text) {
  if (typeof text !== 'string') {
    return { valid: false, parsed: null };
  }
  let trimmed = text.trim();
  if (!trimmed) {
    return { valid: false, parsed: null };
  }
  // 兼容模型输出被 ```json ... ``` 包裹的情况
  const fenced = trimmed.match(/^```(?:json)?\s*([\s\S]*?)\s*```$/i);
  if (fenced) {
    trimmed = fenced[1].trim();
  }
  try {
    return { valid: true, parsed: JSON.parse(trimmed) };
  } catch (_) {
    return { valid: false, parsed: null };
  }
}

function extractAntEnvelope(envelopeJson) {
  let envelope;
  try {
    envelope = JSON.parse(envelopeJson);
  } catch (_) {
    return null;
  }
  if (envelope.code && String(envelope.code).toUpperCase() !== 'OK') {
    throw new Error(`${envelope.code}：${envelope.message || '网关返回错误'}`);
  }
  let resp = envelope.response;
  if (!resp && typeof envelope.entity === 'string') {
    try {
      const entityObj = JSON.parse(envelope.entity);
      resp = entityObj.response || entityObj;
    } catch (_) {
      // ignore
    }
  }
  if (!resp) {
    resp = envelope;
  }
  const resultCode = resp.result_code;
  if (resultCode && String(resultCode).toUpperCase() !== 'OK') {
    throw new Error(`${resultCode}：${resp.result_msg || '网关返回错误'}`);
  }
  return resp.message;
}

function callAntDigitalLlm(config, openAiPayload) {
  return new Promise((resolve, reject) => {
    const gatewayUrl = String(config.gatewayUrl || 'https://stream-openapi.antdigital.com/gateway-stream.do').trim();
    const accessKey = String(config.accessKey || '').trim();
    const secretKey = String(config.secretKey || '').trim();
    const customCode = String(config.customCode || '').trim();
    const productInstanceId = String(config.productInstanceId || 'intellidoctor-skmedisaas-prod').trim();
    const prodCode = String(config.prodCode || 'SKINTELLIDOCTOR').trim();
    const productInstanceCamel = config.productInstanceCamel !== false;

    if (!gatewayUrl || !accessKey || !secretKey || !customCode || !productInstanceId) {
      reject(new Error('请完整填写蚂蚁数科网关地址、AK、SK、租户编码和产品实例 ID'));
      return;
    }

    const reqMsgId = crypto.randomBytes(16).toString('hex');
    const reqTime = new Date().toISOString().replace(/\.\d{3}Z$/, 'Z');
    const sanitizedPayload = { ...openAiPayload };
    delete sanitizedPayload.enable_search;

    const params = {
      base_sdk_version: 'TeaSDK-2.0',
      _prod_code: prodCode,
      req_msg_id: reqMsgId,
      method: 'antdigital.intellidoctor.llm.sse.query',
      version: '1.0',
      access_key: accessKey,
      sign_type: 'HmacSHA1',
      req_time: reqTime,
      [productInstanceCamel ? 'productInstanceId' : 'product_instance_id']: productInstanceId,
      custom_code: customCode,
      trace_id: reqMsgId,
      request_body: JSON.stringify(sanitizedPayload)
    };
    params.sign = computeAntSignature(params, secretKey);

    const formBody = new URLSearchParams(params).toString();
    const parsed = new URL(gatewayUrl);
    const transport = parsed.protocol === 'https:' ? https : http;
    const startedAt = Date.now();
    let firstTokenMs = null;
    let content = '';
    let thinking = '';
    let usage = null;
    let finishReason = '';
    let frameCount = 0;
    let buffered = '';
    let rawError = null;

    const consumeOpenAiObj = obj => {
      if (!obj || typeof obj !== 'object') return;
      if (obj.usage) usage = obj.usage;
      const choices = obj.choices;
      if (Array.isArray(choices) && choices.length > 0) {
        const first = choices[0] || {};
        if (first.finish_reason) finishReason = first.finish_reason;
        const delta = first.delta || {};
        const msg = first.message || {};
        const r = typeof delta.reasoning_content === 'string'
          ? delta.reasoning_content
          : (typeof msg.reasoning_content === 'string' ? msg.reasoning_content : '');
        const c = typeof delta.content === 'string'
          ? delta.content
          : (typeof msg.content === 'string' ? msg.content : '');
        if ((r || c) && firstTokenMs === null) {
          firstTokenMs = Date.now() - startedAt;
        }
        if (r) thinking += r;
        if (c) content += c;
      }
    };

    const processLine = line => {
      if (rawError) return;
      const trimmed = line.trim();
      if (!trimmed || trimmed.startsWith('event:') || trimmed.startsWith('id:') || trimmed.startsWith(':')) return;
      const dataLine = trimmed.startsWith('data:') ? trimmed.slice(5).trim() : trimmed;
      if (!dataLine || dataLine === '[DONE]') return;
      frameCount += 1;
      try {
        const message = extractAntEnvelope(dataLine);
        if (!message || typeof message !== 'string') return;
        const trimmedMsg = message.trim();
        if (trimmedMsg.startsWith('data:')) {
          trimmedMsg.split(/\r?\n/).forEach(sub => {
            const s = sub.trim();
            if (!s.startsWith('data:')) return;
            const payload = s.slice(5).trim();
            if (!payload || payload === '[DONE]') return;
            try {
              consumeOpenAiObj(JSON.parse(payload));
            } catch (_) {
              // ignore unparseable frame
            }
          });
        } else {
          try {
            consumeOpenAiObj(JSON.parse(trimmedMsg));
          } catch (_) {
            // ignore
          }
        }
      } catch (err) {
        rawError = err;
      }
    };

    const req = transport.request(
      {
        protocol: parsed.protocol,
        hostname: parsed.hostname,
        port: parsed.port || (parsed.protocol === 'https:' ? 443 : 80),
        path: parsed.pathname + parsed.search,
        method: 'POST',
        headers: {
          'Content-Type': 'application/x-www-form-urlencoded;charset=UTF-8',
          'Accept': 'text/event-stream',
          'Content-Length': Buffer.byteLength(formBody, 'utf8')
        },
        timeout: 185000
      },
      res => {
        if ((res.statusCode || 0) < 200 || (res.statusCode || 0) >= 300) {
          const errChunks = [];
          res.on('data', c => errChunks.push(c));
          res.on('end', () => {
            reject(new Error(`蚂蚁网关 HTTP ${res.statusCode}：${Buffer.concat(errChunks).toString('utf8').slice(0, 300)}`));
          });
          return;
        }
        res.setEncoding('utf8');
        res.on('data', chunk => {
          buffered += chunk;
          const lines = buffered.split(/\r?\n/);
          buffered = lines.pop();
          lines.forEach(processLine);
        });
        res.on('end', () => {
          if (buffered) processLine(buffered);
          if (rawError) {
            reject(rawError);
            return;
          }
          const durationMs = Date.now() - startedAt;
          const jsonCheck = tryParseJson(content);
          resolve({
            model: sanitizedPayload.model,
            content,
            thinking,
            jsonValid: jsonCheck.valid,
            parsedJson: jsonCheck.parsed,
            durationMs,
            ttftMs: firstTokenMs,
            usage,
            finishReason,
            frameCount,
            reqMsgId
          });
        });
      }
    );
    req.on('timeout', () => req.destroy(new Error('蚂蚁网关请求超时（>185s）')));
    req.on('error', reject);
    req.write(formBody);
    req.end();
  });
}

async function callOpenAiCompatible(config, openAiPayload) {
  const baseUrl = normalizeBaseUrl(config.baseUrl);
  const apiKey = String(config.apiKey || '').trim();
  if (!apiKey) {
    throw new Error('请填写 OpenAI 兼容模型 API Key');
  }
  const endpoint = baseUrl.endsWith('/chat/completions') ? baseUrl : `${baseUrl}/chat/completions`;
  const startedAt = Date.now();
  const payload = { ...openAiPayload, stream: false };
  const resp = await httpRequest(endpoint, {
    method: 'POST',
    timeoutMs: 120000,
    headers: {
      'Content-Type': 'application/json',
      'Authorization': `Bearer ${apiKey}`
    },
    body: JSON.stringify(payload)
  });
  const durationMs = Date.now() - startedAt;
  if (resp.statusCode < 200 || resp.statusCode >= 300) {
    throw new Error(`上游 HTTP ${resp.statusCode}：${resp.body.slice(0, 300)}`);
  }
  const parsed = JSON.parse(resp.body);
  const first = parsed.choices && parsed.choices[0] ? parsed.choices[0] : {};
  const msg = first.message || {};
  const content = typeof msg.content === 'string' ? msg.content : '';
  const thinking = typeof msg.reasoning_content === 'string' ? msg.reasoning_content : '';
  const jsonCheck = tryParseJson(content);
  return {
    model: payload.model,
    content,
    thinking,
    jsonValid: jsonCheck.valid,
    parsedJson: jsonCheck.parsed,
    durationMs,
    ttftMs: null,
    usage: parsed.usage || null,
    finishReason: first.finish_reason || ''
  };
}

async function handleApi(req, res, parsedUrl) {
  const pathname = parsedUrl.pathname;

  if (pathname === '/api/health' && req.method === 'GET') {
    sendJson(res, 200, { ok: true, port: PORT });
    return;
  }

  const body = req.method === 'POST' ? await readJsonBody(req) : {};

  if (pathname === '/api/source/capabilities' && req.method === 'POST') {
    const baseUrl = normalizeBaseUrl(body.baseUrl);
    const resp = await httpRequest(`${baseUrl}/admin/api/auth/capabilities`, { method: 'GET', timeoutMs: 15000 });
    res.writeHead(resp.statusCode || 502, { 'Content-Type': 'application/json; charset=utf-8' });
    res.end(resp.body);
    return;
  }

  if (pathname === '/api/source/login' && req.method === 'POST') {
    const baseUrl = normalizeBaseUrl(body.baseUrl);
    const isBbp = body.authMode === 'bbp';
    const endpoint = isBbp ? `${baseUrl}/admin/api/auth/bbp/login` : `${baseUrl}/admin/api/auth/login`;
    const loginPayload = isBbp
      ? { username: body.username, password: body.password, tenantId: body.tenantId || undefined }
      : { username: body.username, password: body.password };
    const resp = await httpRequest(endpoint, {
      method: 'POST',
      timeoutMs: 20000,
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(loginPayload)
    });
    res.writeHead(resp.statusCode || 502, { 'Content-Type': 'application/json; charset=utf-8' });
    res.end(resp.body);
    return;
  }

  if (pathname === '/api/source/consultations' && req.method === 'POST') {
    const baseUrl = normalizeBaseUrl(body.baseUrl);
    const qs = new URLSearchParams();
    qs.set('current', String(body.current || 1));
    qs.set('size', String(body.size || 15));
    if (body.keyword) qs.set('keyword', String(body.keyword));
    if (body.status) qs.set('status', String(body.status));
    if (body.consultationType) qs.set('consultationType', String(body.consultationType));
    const resp = await httpRequest(`${baseUrl}/admin/api/user-logs/consultations?${qs.toString()}`, {
      method: 'GET',
      timeoutMs: 20000,
      headers: body.token ? { Authorization: `Bearer ${body.token}` } : {}
    });
    res.writeHead(resp.statusCode || 502, { 'Content-Type': 'application/json; charset=utf-8' });
    res.end(resp.body);
    return;
  }

  if (pathname === '/api/source/detail' && req.method === 'POST') {
    const baseUrl = normalizeBaseUrl(body.baseUrl);
    const idLog = encodeURIComponent(String(body.idRun || body.idLog || ''));
    const headers = body.token ? { Authorization: `Bearer ${body.token}` } : {};
    const [detailResp, timelineResp, contextResp] = await Promise.all([
      httpRequest(`${baseUrl}/admin/api/user-logs/consultations/${idLog}`, {
        method: 'GET',
        timeoutMs: 25000,
        headers
      }),
      httpRequest(`${baseUrl}/admin/api/user-logs/consultations/${idLog}/timeline`, {
        method: 'GET',
        timeoutMs: 25000,
        headers
      }).catch(() => ({ statusCode: 0, body: '{}' })),
      httpRequest(`${baseUrl}/admin/api/business-workflow-debug/consultations/${idLog}/context`, {
        method: 'GET',
        timeoutMs: 25000,
        headers
      }).catch(() => ({ statusCode: 0, body: '{}' }))
    ]);

    let detailJson = null;
    let timelineJson = null;
    let contextJson = null;
    try { detailJson = JSON.parse(detailResp.body); } catch (_) { detailJson = { message: detailResp.body }; }
    try { timelineJson = JSON.parse(timelineResp.body); } catch (_) { timelineJson = null; }
    try { contextJson = JSON.parse(contextResp.body); } catch (_) { contextJson = null; }

    if (detailResp.statusCode < 200 || detailResp.statusCode >= 300) {
      sendJson(res, detailResp.statusCode || 502, detailJson);
      return;
    }
    dumpDebug(`source-${decodeURIComponent(idLog)}`, { detailJson, timelineJson, contextJson });
    sendJson(res, 200, {
      code: '0',
      data: {
        detail: detailJson && detailJson.data ? detailJson.data : detailJson,
        timeline: timelineJson && Array.isArray(timelineJson.data) ? timelineJson.data : [],
        context: contextJson && contextResp.statusCode >= 200 && contextResp.statusCode < 300
          ? (contextJson.data || contextJson)
          : null
      }
    });
    return;
  }

  if (pathname === '/api/replay/source-execute' && req.method === 'POST') {
    const baseUrl = normalizeBaseUrl(body.baseUrl);
    const headers = {
      'Content-Type': 'application/json',
      ...(body.token ? { Authorization: `Bearer ${body.token}` } : {})
    };
    const resp = await httpRequest(`${baseUrl}/admin/api/business-workflow-debug/execute`, {
      method: 'POST',
      timeoutMs: 120000,
      headers,
      body: JSON.stringify(body.executeRequest || {})
    });
    res.writeHead(resp.statusCode || 502, { 'Content-Type': 'application/json; charset=utf-8' });
    res.end(resp.body);
    return;
  }

  if (pathname === '/api/replay/antdigital' && req.method === 'POST') {
    const messages = maskMessages(body.messages || [], body.patientName, body.maskPii !== false);
    const openAiPayload = {
      model: String((body.antConfig && body.antConfig.model) || 'DTMedicus-LLM').trim(),
      messages
    };
    if (body.params && typeof body.params === 'object') {
      // 严格跟随生产请求参数：生产没传的参数（如 temperature、max_tokens）这里也不传，避免测试页引入额外差异
      ['stream', 'temperature', 'max_tokens', 'top_p', 'top_k', 'seed', 'stop', 'response_format', 'enable_thinking', 'presence_penalty', 'frequency_penalty']
        .forEach(k => { if (body.params[k] !== undefined) openAiPayload[k] = body.params[k]; });
      if (openAiPayload.stream === undefined) openAiPayload.stream = body.stream !== false;
    } else {
      openAiPayload.stream = body.stream !== false;
      openAiPayload.temperature = typeof body.temperature === 'number' ? body.temperature : 0.2;
      if (body.enableThinking === true || body.enableThinking === false) {
        openAiPayload.enable_thinking = body.enableThinking;
      }
    }
    const result = await callAntDigitalLlm(body.antConfig || {}, openAiPayload);
    dumpDebug('replay-ant', { request: openAiPayload, result });
    sendJson(res, 200, {
      code: '0',
      data: {
        ...result,
        maskedApplied: body.maskPii !== false,
        sentMessages: messages
      }
    });
    return;
  }

  if (pathname === '/api/replay/openai' && req.method === 'POST') {
    const messages = maskMessages(body.messages || [], body.patientName, body.maskPii === true);
    const openAiPayload = {
      model: String((body.openaiConfig && body.openaiConfig.model) || '').trim(),
      messages,
      temperature: typeof body.temperature === 'number' ? body.temperature : 0.2
    };
    if (body.enableThinking === true || body.enableThinking === false) {
      openAiPayload.enable_thinking = body.enableThinking;
    }
    const result = await callOpenAiCompatible(body.openaiConfig || {}, openAiPayload);
    sendJson(res, 200, {
      code: '0',
      data: {
        ...result,
        maskedApplied: body.maskPii === true
      }
    });
    return;
  }

  sendJson(res, 404, { code: 'NOT_FOUND', message: '未找到接口：' + pathname });
}

const server = http.createServer(async (req, res) => {
  try {
    const parsedUrl = new URL(req.url, `http://${HOST}:${PORT}`);
    if (parsedUrl.pathname.startsWith('/api/')) {
      await handleApi(req, res, parsedUrl);
      return;
    }
    if (parsedUrl.pathname === '/' || parsedUrl.pathname === '/index.html') {
      const html = fs.readFileSync(INDEX_HTML_PATH, 'utf8');
      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' });
      res.end(html);
      return;
    }
    if (parsedUrl.pathname === '/case-viewer.html') {
      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' });
      res.end(fs.readFileSync(path.join(__dirname, 'case-viewer.html'), 'utf8'));
      return;
    }
    res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
    res.end('Not Found');
  } catch (err) {
    sendJson(res, 500, {
      code: 'ERROR',
      message: err && err.message ? err.message : '服务处理异常'
    });
  }
});

server.listen(PORT, HOST, () => {
  console.log(`PCIE 模型 A/B 回放对比工具已启动：http://${HOST}:${PORT}`);
});
