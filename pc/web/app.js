'use strict';

const byId = (id) => document.getElementById(id);
const views = { thread: byId('thread'), backup: byId('backup') };
let chats = [];
let openChat = null;
let oldest = null; // where the next older messages start, null when all are shown
let isLoading = false;
let shownState = '';
let messageCount = -1;
let shown = []; // the messages of the open chat that are loaded, oldest first
let isAtNewest = true;
let changes = -1;
let replies = [];
let isPhoneHere = false;
let canReply = false;
let isSending = false;
let isNearEnd = true;
const drafts = new Map();
const missingFiles = new Set(); // pictures that weren't on this computer yet when they were shown

/** Text only ever goes in as text, so nothing in a message can act as part of this page. */
function element(tag, options = {}, ...children) {
  const { className, ...attributes } = options;
  const made = document.createElement(tag);
  if (className) made.className = className;
  for (const [name, value] of Object.entries(attributes)) {
    if (name.startsWith('on')) made.addEventListener(name.slice(2), value);
    else made.setAttribute(name, value);
  }
  made.append(...children.filter((child) => child !== null && child !== ''));
  return made;
}

async function get(path) {
  const response = await fetch(path);
  if (!response.ok) throw new Error(await response.text());
  return response.json();
}

async function post(path, body = '') {
  const response = await fetch(path, { method: 'POST', headers: { 'X-Window': '1' }, body });
  if (!response.ok) {
    showNotice(await response.text());
    return false;
  }
  showState(await response.json());
  return true;
}

const dayOf = (time) => new Date(time).toLocaleDateString(undefined, { weekday: 'long', year: 'numeric', month: 'long', day: 'numeric' });
const clockOf = (time) => new Date(time).toLocaleTimeString(undefined, { hour: 'numeric', minute: '2-digit' });
const exactOf = (time) => new Date(time).toLocaleString();
const sizeOf = (bytes) => (bytes >= 1e12 ? `${(bytes / 1e12).toFixed(1)} TB` : `${Math.round(bytes / 1e9)} GB`);

function shortTime(time) {
  const date = new Date(time);
  const now = new Date();
  if (date.toDateString() === now.toDateString()) return clockOf(time);
  const isThisYear = date.getFullYear() === now.getFullYear();
  return date.toLocaleDateString(undefined, isThisYear ? { month: 'short', day: 'numeric' } : { year: 'numeric', month: 'short', day: 'numeric' });
}

function initials(chat) {
  const letters = chat.name.split(/[\s,]+/).filter((word) => /^\p{L}/u.test(word)).map((word) => [...word][0]);
  return letters.slice(0, 2).join('').toUpperCase() || '#';
}

function showNotice(text) {
  byId('notice').textContent = text;
  byId('notice').hidden = !text;
}

function showView(name) {
  for (const [key, view] of Object.entries(views)) view.hidden = key !== name;
}

// ---- Chats

function chatRow(chat, title, time, preview, onclick) {
  const isOpen = openChat !== null && chat.id === openChat.id && !views.thread.hidden;
  return element('button', { className: isOpen ? 'chat open' : 'chat', onclick },
    element('div', { className: 'circle' }, initials(chat)),
    element('div', {},
      element('div', { className: 'line' }, element('span', {}, title), element('time', {}, shortTime(time))),
      element('div', { className: 'preview' }, preview)));
}

function showChats(list = chats) {
  byId('chats').replaceChildren(...list.map((chat) => chatRow(chat, chat.name, chat.lastAt, chat.preview, () => showChat(chat))));
}

async function loadChats() {
  chats = await get('api/chats');
  if (!byId('search').value.trim()) showChats();
}

async function search() {
  const words = byId('search').value.trim();
  if (!words) return showChats();
  const people = chats.filter((chat) => chat.name.toLowerCase().includes(words.toLowerCase()));
  showChats(people);
  if (words.length < 2) return;
  const found = await get(`api/search?words=${encodeURIComponent(words)}`);
  if (words !== byId('search').value.trim()) return; // typed on meanwhile
  const rows = found.map((message) => {
    const chat = chats.find((one) => one.id === message.chatId) ?? { id: message.chatId, name: message.chatName };
    return chatRow(chat, message.chatName, message.sentAt, message.text || 'Words in a picture', () => showChat(chat, message));
  });
  byId('chats').append(...rows);
  if (!people.length && !rows.length) byId('chats').append(element('p', { className: 'empty' }, 'Nothing found'));
}

// ---- One chat

async function showChat(chat, target = null) {
  if (openChat) drafts.set(openChat.id, byId('reply').value);
  openChat = chat;
  shown = [];
  isAtNewest = !target;
  byId('chatName').textContent = chat.name;
  byId('reply').value = drafts.get(chat.id) ?? '';
  views.thread.replaceChildren();
  showView('thread');
  showComposer();
  if (!byId('search').value.trim()) showChats();
  // A search result opens with it as the last message, so what came before it is in view.
  oldest = target ? { sentAt: target.sentAt, id: `${target.id}\uffff` } : { sentAt: '', id: '' };
  await loadOlder();
  if (target) {
    views.thread.lastElementChild?.classList.add('found');
    views.thread.append(element('p', { className: 'system' }, element('button', { className: 'quiet', onclick: () => showChat(chat) }, 'Go to the newest messages')));
  } else byId('reply').focus();
  views.thread.scrollTop = views.thread.scrollHeight;
  isNearEnd = true;
}

const pageBefore = (chat, sentAt, id) => get(`api/messages?chat=${encodeURIComponent(chat.id)}&before=${sentAt}&beforeId=${encodeURIComponent(id)}`);

async function loadOlder() {
  if (isLoading || !oldest || !openChat) return;
  const chat = openChat;
  isLoading = true;
  try {
    const messages = await pageBefore(chat, oldest.sentAt, oldest.id);
    if (chat !== openChat) return;
    oldest = messages.length ? messages[0] : null;
    shown = [...messages, ...shown];
    drawThread(chat);
  } finally {
    isLoading = false;
    if (chat !== openChat) await loadOlder(); // another chat was opened meanwhile
  }
}

/** Something came in, went out or was deleted. Only the newest page is asked for again. */
async function loadNewest() {
  if (isLoading || !openChat || !isAtNewest || views.thread.hidden) return;
  const chat = openChat;
  isLoading = true;
  try {
    const messages = await pageBefore(chat, '', '');
    if (chat !== openChat) return;
    const isBefore = (one, other) => one.sentAt < other.sentAt || (one.sentAt === other.sentAt && one.id < other.id);
    shown = [...(messages.length ? shown.filter((one) => isBefore(one, messages[0])) : []), ...messages];
    drawThread(chat);
  } finally {
    isLoading = false;
    if (chat !== openChat) await loadOlder();
  }
}

/** Rows that didn't change stay as they are, so a video goes on playing and a selection stays. */
function drawThread(chat) {
  const thread = views.thread;
  const fromEnd = thread.scrollHeight - thread.scrollTop;
  const wasAtEnd = fromEnd - thread.clientHeight < 60;
  const before = new Map([...thread.children].map((row) => [row.dataset.key, row]));
  const rows = [];
  const keep = (key, make) => {
    const row = before.get(key) ?? make();
    row.dataset.key = key;
    rows.push(row);
  };
  let day = '';
  for (const message of shown) {
    if (dayOf(message.sentAt) !== day) {
      day = dayOf(message.sentAt);
      const name = day;
      keep(`day ${name}`, () => element('p', { className: 'day' }, name));
    }
    keep(JSON.stringify([message, message.files.some((file) => file.path && missingFiles.has(file.path)) ? changes : 0]), () => messageRow(message, chat));
  }
  if (isAtNewest) for (const reply of replies.filter((one) => one.chatId === chat.id)) keep(`reply ${JSON.stringify(reply)} ${isPhoneHere}`, () => replyRow(reply));
  const isSame = rows.length === thread.children.length && rows.every((row, index) => row === thread.children[index]);
  if (isSame) return;
  thread.replaceChildren(...rows);
  thread.scrollTop = wasAtEnd ? thread.scrollHeight : thread.scrollHeight - fromEnd;
}

// ---- Replying

function replyRow(reply) {
  const state = reply.isFailed ? "Not sent, the phone didn't take it in time" : isPhoneHere ? 'Going to your phone' : 'Waiting for your phone';
  return element('div', { className: reply.isFailed ? 'message failed' : 'message waiting' },
    element('div', { className: 'bubble' }, reply.text),
    element('small', {}, state),
    reply.isFailed ? element('div', { className: 'buttons' },
      button('Try again', () => post('api/reply-again', reply.id)), button('Remove', () => post('api/reply-remove', reply.id), 'quiet')) : null);
}

function showComposer() {
  byId('composer').hidden = views.thread.hidden || !openChat || !canReply;
  const field = byId('reply');
  field.placeholder = isPhoneHere ? `Message ${openChat?.name ?? ''}` : "Your phone isn't connected right now";
  field.style.height = 'auto';
  field.style.height = `${Math.min(field.scrollHeight, 180)}px`;
  byId('send').disabled = !field.value.trim();
}

async function sendReply() {
  const field = byId('reply');
  const text = field.value.trim();
  if (!text || !openChat || isSending) return;
  isSending = true;
  try {
    const wasSent = await post('api/reply', JSON.stringify({ chat: openChat.id, text }));
    if (!wasSent) return;
    if (field.value.trim() === text) field.value = '';
    drafts.delete(openChat.id);
    if (!isAtNewest) await showChat(openChat);
    views.thread.scrollTop = views.thread.scrollHeight;
  } finally {
    isSending = false;
    showComposer();
  }
}

function fileView(file) {
  if (!file.path) return element('small', {}, "A file the phone didn't have");
  const source = `media/${encodeURIComponent(file.path)}`;
  const link = () => element('a', { className: 'bubble', href: source, download: file.name || file.path }, file.name || 'File');
  switch (file.mime.split('/')[0]) {
    case 'image': {
      const image = element('img', { src: source, alt: 'Photo', loading: 'lazy', onclick: () => openPicture(source) });
      image.addEventListener('error', () => { missingFiles.add(file.path); image.replaceWith(link()); }); // not here yet, or a kind browsers can't show
      image.addEventListener('load', () => { missingFiles.delete(file.path); if (isAtNewest && isNearEnd) views.thread.scrollTop = views.thread.scrollHeight; });
      return image;
    }
    case 'video': return element('video', { src: source, controls: '', preload: 'metadata' });
    case 'audio': return element('audio', { src: source, controls: '', preload: 'none' });
    default: return link();
  }
}

function messageRow(message, chat) {
  if (message.isSystem) return element('p', { className: 'system' }, message.text);
  const quote = message.quote && element('blockquote', {}, element('b', {}, message.quote.sender), element('br'), message.quote.text);
  const details = [clockOf(message.sentAt), message.isRcs ? 'RCS' : 'SMS/MMS', message.status, message.reactions.map((one) => one.emoji).join(' ')];
  return element('div', { className: message.isIncoming ? 'message in' : 'message' },
    message.isIncoming && chat.isGroup ? element('small', {}, message.sender) : null,
    ...message.files.map(fileView),
    message.text || quote ? element('div', { className: 'bubble' }, quote ?? null, message.text) : null,
    element('small', { title: exactOf(message.sentAt) }, details.filter(Boolean).join(' · ')));
}

function openPicture(source) {
  byId('viewer').replaceChildren(element('img', { src: source, alt: 'Photo' }));
  byId('viewer').hidden = false;
}

// ---- Backup

function showBackup() {
  openChat = null;
  byId('search').value = '';
  byId('chatName').textContent = 'Backup';
  showView('backup');
  showComposer();
  showChats();
}

const button = (text, onclick, className = '') => element('button', { onclick, className }, text);

function folderPart(state) {
  if (!state.folder) {
    return [element('h3', {}, '1. Where should it go?'),
      element('p', {}, 'Any drive on this computer or a network drive. A folder named MMR Messages Backup is made there.'),
      element('div', { className: 'buttons' }, button('Pick a folder', () => post('api/pick-folder')))];
  }
  return [element('h3', {}, 'Folder'),
    element('p', { className: 'path' }, state.folder),
    element('p', {}, state.isFolderThere ? `${sizeOf(state.freeBytes)} free. Everything in it is normal files: photos in media, readable chats in Chats.` : "It can't be reached right now. Is the drive connected?"),
    element('div', { className: 'buttons' }, button('Open', () => post('api/open-folder')), button('Use another folder', () => post('api/pick-folder'), 'quiet'))];
}

function phonePart(state) {
  if (state.code) {
    return [element('h3', {}, 'Connect your phone'),
      element('p', {}, 'On the phone: Settings > Backup > Home Computer. Then type this code. It works once, for 10 minutes.'),
      element('p', { className: 'code' }, state.code.match(/.{4}/g).join('-')),
      element('p', {}, `If the phone doesn't find this computer, use one of these addresses: ${state.addresses.join(', ')}`),
      element('div', { className: 'buttons' }, button('Cancel', () => post('api/stop-pairing'), 'quiet'))];
  }
  if (!state.phone) {
    return [element('h3', {}, '2. Connect your phone'),
      element('p', {}, state.folder ? 'You type a code once. After that the phone sends what is new each day.' : 'Pick a folder first.'),
      element('div', { className: 'buttons' }, state.folder ? button('Show the code', () => post('api/pair')) : null)];
  }
  const { done, total, isPaused } = state.progress;
  return [element('h3', {}, state.phone),
    element('p', {}, state.lastBackupAt ? `Last backup ${exactOf(state.lastBackupAt)}. ${state.messages.toLocaleString()} messages.` : 'Connected. No complete backup yet.'),
    ...(total ? [element('progress', { max: total, value: done }), element('p', {}, `${isPaused ? "Paused at" : "Receiving"} file ${done.toLocaleString()} of ${total.toLocaleString()}.${isPaused ? " It goes on when the phone is back." : ""}`)] : []),
    element('div', { className: 'buttons' }, button('Connect another phone', () => post('api/pair'), 'quiet'), button('Disconnect', () => post('api/unpair'), 'quiet'))];
}

function showState(state) {
  showNotice(state.problem || (state.folder && !state.isFolderThere ? "The backup folder can't be reached. Is the drive connected?" : ''));
  if (state.messages !== messageCount) {
    messageCount = state.messages;
    loadChats().catch((error) => showNotice(error.message));
  }
  const hasNews = state.changes !== changes;
  const hasOtherReplies = JSON.stringify([state.replies, state.isPhoneHere]) !== JSON.stringify([replies, isPhoneHere]);
  const isFirst = changes < 0;
  ({ changes, replies, isPhoneHere } = state);
  canReply = Boolean(state.phone) && state.hadPhone;
  if (hasNews && !isFirst) {
    loadChats().catch((error) => showNotice(error.message));
    loadNewest().catch((error) => showNotice(error.message));
  } else if (hasOtherReplies && openChat && !views.thread.hidden) drawThread(openChat);
  showComposer();
  const { changes: ignored, replies: alsoIgnored, ...backupState } = state;
  const described = JSON.stringify(backupState);
  if (described === shownState) return; // keeps the focus and the selection
  shownState = described;
  views.backup.replaceChildren(element('div', {}, ...folderPart(state), ...phonePart(state),
    ...(state.phone ? [element('h3', {}, 'Reply from here'),
      element('p', {}, state.isPhoneHere ? 'Your phone is connected. What you write in a chat goes out from it.' : "Your phone isn't connected. On the phone: Settings > Backup > Reply from the Computer."),
      element('p', {}, 'To use it away from home, a tunnel such as Cloudflare Tunnel has to lead to http://localhost:47822 on this computer.')] : []),
    element('h3', {}, 'Start with Windows'),
    element('p', {}, state.startsByItself ? 'On. It waits in the background, without a window.' : 'Off. Backups only work while this program runs.'),
    element('div', { className: 'buttons' }, button(state.startsByItself ? 'Turn off' : 'Turn on', () => post('api/startup', state.startsByItself ? 'off' : 'on'), state.startsByItself ? 'quiet' : '')),
    element('h3', {}, 'Good to know'),
    element('p', {}, 'Locked and blocked chats are not shown here or in the readable pages, but the copies hold them, so they can be restored. Chats set to "Don\'t sync" on the phone are left out completely. Nothing here has a password: anyone who can open the folder can read it.')));
}

async function refresh() {
  try {
    showState(await get('api/state'));
  } catch {
    showNotice('The program was closed. Start MMR Messages again.');
  }
}

byId('openBackup').addEventListener('click', showBackup);
byId('viewer').addEventListener('click', () => { byId('viewer').hidden = true; });
document.addEventListener('keydown', (event) => { if (event.key === 'Escape') byId('viewer').hidden = true; });
views.thread.addEventListener('scroll', () => {
  isNearEnd = views.thread.scrollHeight - views.thread.scrollTop - views.thread.clientHeight < 60;
  if (views.thread.scrollTop < 600) loadOlder().catch((error) => showNotice(error.message));
});
let searchTimer = 0;
byId('search').addEventListener('input', () => { clearTimeout(searchTimer); searchTimer = setTimeout(() => search().catch((error) => showNotice(error.message)), 250); });

refresh().then(() => {
  const state = JSON.parse(shownState || '{}');
  if (!state.folder || !state.phone) showBackup();
  else views.thread.replaceChildren(element('p', { className: 'empty' }, 'Pick a chat'));
});
setInterval(refresh, 1500);

byId('reply').addEventListener('input', showComposer);
byId('reply').addEventListener('keydown', (event) => {
  if (event.key !== 'Enter' || event.shiftKey || event.isComposing) return;
  event.preventDefault();
  sendReply();
});
byId('send').addEventListener('click', sendReply);
