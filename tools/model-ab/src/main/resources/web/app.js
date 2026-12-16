'use strict';

const form = document.querySelector('#controls');
const runButton = document.querySelector('#run');
const sampleField = document.querySelector('#samples');
const modeField = document.querySelector('#modes');
const environment = document.querySelector('#environment');
const inputPreview = document.querySelector('#messages');
const sides = ['baseline', 'dtmedicus'];
let samples = [];

async function initialize() {
  try {
    const response = await fetch('/api/status');
    if (!response.ok) throw new Error('本地后端暂不可用');
    const info = await response.json();
    environment.textContent = info.demo ? '演示模式 · 模拟数据' : '真实联调 · 后端凭据';
    environment.dataset.demo = String(info.demo);
    document.querySelector('#baseline .model-id').textContent = info.baseline;
    const thinking = info.enableThinking === undefined ? '' : ' · enable_thinking ' + info.enableThinking;
    document.querySelector('#parameters').textContent = 'temperature ' + info.temperature + ' · max_tokens ' + info.maxTokens + thinking;
    samples = info.samples;
    const options = document.querySelector('#sample-options');
    for (const sample of samples) {
      const label = document.createElement('label');
      const radio = document.createElement('input');
      radio.type = 'radio';
      radio.name = 'sample';
      radio.value = sample.id;
      radio.checked = options.children.length === 0;
      const text = document.createElement('span');
      text.textContent = sample.label;
      label.append(radio, text);
      options.append(label);
    }
    showInput(samples[0].id);
    setBusy(false);
  } catch (error) {
    environment.textContent = '本地后端暂不可用';
  }
}

function showInput(id) {
  const sample = samples.find(item => item.id === id);
  inputPreview.replaceChildren();
  for (const message of sample.messages) {
    const role = document.createElement('p');
    role.className = 'message-role';
    role.textContent = message.role === 'system' ? '系统提示' : '用户输入';
    const content = document.createElement('pre');
    content.className = 'message-content';
    content.tabIndex = 0;
    content.textContent = message.content;
    inputPreview.append(role, content);
  }
}

function setBusy(busy) {
  runButton.disabled = busy;
  sampleField.disabled = busy;
  modeField.disabled = busy;
  runButton.textContent = busy ? '对比中…' : '运行对比';
}

function setStatus(element, value, tone) {
  element.textContent = value;
  element.dataset.tone = tone;
}

const formatMs = value => Number.isFinite(value) ? value.toLocaleString('zh-CN') + ' ms' : '—';

async function runModel(side, stream, request) {
  const panel = document.getElementById(side);
  const status = panel.querySelector('.status');
  const first = panel.querySelector('.first');
  const total = panel.querySelector('.total');
  const output = panel.querySelector('.output');
  const issue = panel.querySelector('.issue');
  first.textContent = '—';
  total.textContent = '—';
  output.textContent = '';
  issue.textContent = '';
  issue.hidden = true;
  panel.querySelector('.first-label').textContent = stream ? '首字耗时' : '首包耗时';
  setStatus(status, '等待响应…', 'running');

  function showIssue(message) {
    issue.textContent = message;
    issue.hidden = false;
    if (!output.textContent) output.textContent = '没有收到模型正文。';
  }

  try {
    const response = await fetch('/api/compare', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Model-AB': '1' },
      body: JSON.stringify(request)
    });
    if (!response.ok) {
      const failure = await response.json();
      throw new Error(failure.error || '本地接口返回 HTTP ' + response.status);
    }
    const reader = response.body.getReader();
    const decoder = new TextDecoder();
    let pending = '';
    let terminal = false;
    try {
      while (!terminal) {
        const { done, value } = await reader.read();
        if (done) break;
        pending += decoder.decode(value, { stream: true });
        let boundary;
        while ((boundary = pending.indexOf('\n\n')) !== -1) {
          const frame = pending.slice(0, boundary);
          pending = pending.slice(boundary + 2);
          if (!frame.startsWith('data: ')) continue;
          const event = JSON.parse(frame.slice(6));
          if (Number.isFinite(event.firstMs)) first.textContent = formatMs(event.firstMs);
          if (event.type === 'delta') {
            output.append(document.createTextNode(event.text));
            setStatus(status, stream ? '接收中…' : '解析中…', 'running');
            continue;
          }
          if (event.type === 'done' || event.type === 'error') {
            terminal = true;
            total.textContent = formatMs(event.totalMs);
            if (event.type === 'error') {
              setStatus(status, '请求失败', 'error');
              showIssue(event.error);
            } else if (event.jsonOk === false) {
              setStatus(status, 'JSON 未通过', 'error');
              showIssue(event.jsonIssue);
            } else {
              setStatus(status, event.jsonOk ? 'JSON 通过' : '已完成', 'done');
            }
            break;
          }
        }
      }
    } finally {
      await reader.cancel().catch(() => {});
    }
    if (!terminal) throw new Error('本地流提前结束，未收到完整结果');
  } catch (error) {
    setStatus(status, '请求失败', 'error');
    showIssue(error instanceof TypeError ? '无法连接本地验证工具' : error.message);
  }
}

form.addEventListener('change', event => {
  if (event.target.name === 'sample') showInput(event.target.value);
});
form.addEventListener('submit', async event => {
  event.preventDefault();
  if (runButton.disabled) return;
  const data = new FormData(form);
  const sample = data.get('sample');
  const stream = data.get('mode') === 'stream';
  setBusy(true);
  try {
    await Promise.all(sides.map(side => runModel(side, stream, { side, sample, stream })));
  } finally {
    setBusy(false);
  }
});
initialize();
