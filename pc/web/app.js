'use strict';

const byId = (id) => document.getElementById(id);
const views = { thread: byId('thread'), backup: byId('backup'), newChat: byId('newChat') };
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
let canDoAll = false; // the phone's version takes more than plain texts
let placed = {};
let wantedCount = -1;
let look = {};
let contacts = [];
let people = []; // picked for a new chat
let attached = []; // files for the next message
let answered = null; // the message that is replied to
const drafts = new Map();
const usualEmojis = ['👍', '❤️', '😂', '😮', '😢', '😠', '👎'];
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
  if (chat.isGroup && chat.size) return String(chat.size);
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

function circleOf(chat) {
  if (chat.photo) return element('img', { className: 'circle', alt: '', src: `photo?chat=${encodeURIComponent(chat.id)}&of=${chat.photo}` });
  const { circle, onCircle } = chat.look ?? {};
  return element('div', { className: 'circle', ...(circle ? { style: `background:${circle};color:${onCircle}` } : {}) }, initials(chat));
}

function chatRow(chat, title, time, preview, onclick) {
  const isOpen = openChat !== null && chat.id === openChat.id && !views.thread.hidden;
  return element('button', { className: ['chat', isOpen && 'open', chat.isUnread && 'unread'].filter(Boolean).join(' '), onclick },
    circleOf(chat),
    element('div', {},
      element('div', { className: 'line' }, element('span', {}, title), element('time', {}, shortTime(time))),
      element('div', { className: 'preview' }, preview)));
}

function showChats(list = chats) {
  byId('chats').replaceChildren(...list.map((chat) => chatRow(chat, chat.name, chat.lastAt, chat.preview, () => showChat(chat))));
}

async function loadChats() {
  chats = await get('api/chats');
  if (openChat?.id) {
    const fresh = chats.find((chat) => chat.id === openChat.id);
    if (fresh) openChat = Object.assign(openChat, fresh);
    noteRead();
  }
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
  leaveChat();
  openChat = chat;
  colorThread(chat);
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
  noteRead();
}

function leaveChat() {
  if (openChat) drafts.set(openChat.id, byId('reply').value);
  attached = [];
  answered = null;
  showAttached();
}

/** Only what is really in front of the user counts as read, here and on the phone. */
function noteRead() {
  if (!canDoAll || !openChat?.isUnread || !isAtNewest || !isNearEnd || views.thread.hidden || !document.hasFocus()) return;
  openChat.isUnread = false;
  post('api/read', openChat.id).catch((error) => showNotice(error.message));
}

const pageBefore = (chat, sentAt, id) => get(`api/messages?chat=${encodeURIComponent(chat.id)}&before=${sentAt}&beforeId=${encodeURIComponent(id)}`);

async function loadOlder() {
  if (isLoading || !oldest || !openChat?.id) return;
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
  if (isLoading || !openChat?.id || !isAtNewest || views.thread.hidden) return;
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
  if (isAtNewest) for (const reply of replies.filter((one) => (chat.id ? one.chatId === chat.id : !one.chatId && String(one.people) === String(chat.people)))) keep(`reply ${JSON.stringify(reply)} ${isPhoneHere}`, () => replyRow(reply));
  const isSame = rows.length === thread.children.length && rows.every((row, index) => row === thread.children[index]);
  if (isSame) return;
  thread.replaceChildren(...rows);
  thread.scrollTop = wasAtEnd ? thread.scrollHeight : thread.scrollHeight - fromEnd;
}

// ---- Replying

function replyRow(reply) {
  const state = reply.isFailed ? "Not sent, the phone didn't take it in time" : isPhoneHere ? 'Going to your phone' : 'Waiting for your phone';
  return element('div', { className: reply.isFailed ? 'message failed' : 'message waiting' },
    ...(reply.files ?? []).map((file) => element('div', { className: 'bubble' }, file.name)),
    reply.text || reply.emoji ? element('div', { className: 'bubble' }, reply.emoji ? `${reply.emoji} on a message` : reply.text) : null,
    element('small', {}, state),
    reply.isFailed ? element('div', { className: 'buttons' },
      button('Try again', () => post('api/reply-again', reply.id)), button('Remove', () => post('api/reply-remove', reply.id), 'quiet')) : null);
}

function showComposer() {
  const isNew = !views.newChat.hidden && people.length > 0;
  byId('composer').hidden = !canReply || !(isNew || (!views.thread.hidden && openChat && !openChat.isClosed));
  byId('replyHint').hidden = canReply || views.thread.hidden || !openChat || openChat.isClosed;
  byId('attach').hidden = !canDoAll;
  byId('startChat').hidden = !canReply || !canDoAll;
  const field = byId('reply');
  field.placeholder = isPhoneHere ? `Message ${isNew ? people.map((one) => one.name).join(', ') : openChat?.name ?? ''}` : "Your phone isn't connected right now";
  field.style.height = 'auto';
  field.style.height = `${Math.min(field.scrollHeight, 180)}px`;
  byId('send').disabled = isSending || !(field.value.trim() || attached.length);
}

async function sendReply() {
  const field = byId('reply');
  const text = field.value.trim();
  if (!(text || attached.length) || isSending) return;
  if (!views.newChat.hidden && people.length) {
    const files = attached;
    await showChat({ id: '', name: people.map((one) => one.name).join(', '), isGroup: people.length > 1, people: people.map((one) => one.number) });
    attached = files;
    field.value = text;
    showAttached();
  }
  if (!openChat) return;
  isSending = true;
  showComposer();
  const chat = openChat;
  try {
    const files = [];
    for (const one of attached) files.push(one.kept ??= await keepFile(one.file));
    const wasSent = await post('api/reply', JSON.stringify({ chat: chat.id, people: chat.people ?? [], text, files, replyTo: answered?.id ?? '' }));
    if (!wasSent || chat !== openChat) return;
    if (field.value.trim() === text) field.value = '';
    attached = [];
    answered = null;
    showAttached();
    drafts.delete(chat.id);
    if (!isAtNewest) await showChat(chat);
    views.thread.scrollTop = views.thread.scrollHeight;
  } catch (error) {
    showNotice(error.message);
  } finally {
    isSending = false;
    showComposer();
  }
}

async function keepFile(file) {
  const response = await fetch(`api/attach?name=${encodeURIComponent(file.name)}&mime=${encodeURIComponent(file.type)}`, { method: 'POST', headers: { 'X-Window': '1' }, body: file });
  if (!response.ok) throw new Error(await response.text());
  return response.json();
}

const canAttach = () => canReply && canDoAll && !byId('composer').hidden;

function addFiles(files) {
  if (!canAttach() || !files.length) return;
  const fitting = files.filter((file) => file.size > 0 && file.size <= 100 * 1024 * 1024);
  showNotice(fitting.length < files.length ? 'A file can have up to 100 MB, and folders and empty files can\'t be sent.' : '');
  const all = [...attached, ...fitting.map((file) => ({ file, kept: null }))];
  if (all.length > 10) showNotice('10 files at most in one message.');
  attached = all.slice(0, 10);
  showAttached();
  byId('reply').focus();
}

/** What goes along with the next message: the one that is answered, and files. */
function showAttached() {
  const box = byId('attached');
  box.querySelectorAll('img').forEach((image) => URL.revokeObjectURL(image.src));
  const remove = (onclick) => element('button', { className: 'quiet', title: 'Remove', 'aria-label': 'Remove', onclick }, '✕');
  box.replaceChildren(
    ...(answered ? [element('div', { className: 'answering' }, element('b', {}, answered.isIncoming ? answered.sender || openChat.name : 'You'), element('span', {}, answered.text || 'Photo or file'),
      remove(() => { answered = null; showAttached(); }))] : []),
    ...attached.map((one) => element('div', { className: 'file' },
      one.file.type.startsWith('image/') ? element('img', { src: URL.createObjectURL(one.file), alt: '' }) : null,
      element('span', {}, one.file.name), remove(() => { attached = attached.filter((other) => other !== one); showAttached(); }))));
  box.hidden = !answered && !attached.length;
  showComposer();
}

// ---- New chat

const digitsOf = (text) => text.replace(/\D/g, '');

async function showNewChat() {
  leaveChat();
  openChat = null;
  people = [];
  byId('chatName').textContent = 'New chat';
  byId('reply').value = '';
  byId('who').value = '';
  showView('newChat');
  showChats();
  contacts = await get('api/contacts');
  showMatches();
  byId('who').focus();
}

function pick(person) {
  if (!people.some((one) => digitsOf(one.number) === digitsOf(person.number))) people.push(person);
  byId('who').value = '';
  byId('who').focus();
  showMatches();
}

function showMatches() {
  const typed = byId('who').value.trim();
  const words = typed.toLowerCase();
  const digits = digitsOf(typed);
  byId('people').replaceChildren(...people.map((one) => element('button', { className: 'quiet', title: 'Remove', onclick: () => { people = people.filter((other) => other !== one); showMatches(); } }, `${one.name} ✕`)));
  const open = people.length ? [] : chats.filter((chat) => words && chat.name.toLowerCase().includes(words)).slice(0, 5);
  const found = contacts.filter((one) => one.name.toLowerCase().includes(words) || (digits.length > 2 && digitsOf(one.number).includes(digits))).slice(0, 60);
  const row = (name, detail, onclick) => element('button', { className: 'chat', onclick }, element('div', {}, element('div', {}, name), element('div', { className: 'preview' }, detail)));
  const isNumber = digits.length >= 3 && /^[\d\s()+.-]+$/.test(typed);
  byId('matches').replaceChildren(
    ...(isNumber ? [row(typed, 'Use this number', () => pick({ name: typed, number: typed }))] : []),
    ...open.map((chat) => row(chat.name, 'Open chat', () => showChat(chat))),
    ...found.map((one) => row(one.name, [one.label, one.number].filter(Boolean).join(' · '), () => pick(one))),
    ...(typed && !isNumber && !open.length && !found.length ? [element('p', { className: 'empty' }, 'Nobody found. A phone number works too.')] : []));
  showComposer();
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
  const color = message.isIncoming ? null : look.sims?.[message.simId] ?? (message.isRcs ? [chat.look?.rcs, chat.look?.rcsText] : [chat.look?.out, chat.look?.outText]);
  const style = color?.[0] ? { style: `background:${color[0]};color:${color[1]}` } : {};
  return element('div', { className: message.isIncoming ? 'message in' : 'message' },
    message.isIncoming && chat.isGroup ? element('small', {}, message.sender) : null,
    ...message.files.map(fileView),
    message.text || quote ? element('div', { className: 'bubble', ...style }, quote ?? null, message.text) : null,
    element('small', { title: exactOf(message.sentAt) }, details.filter(Boolean).join(' · ')),
    canDoAll && !chat.isClosed ? messageTools(message, chat) : null);
}

/** Shown while the mouse is over a message. */
function messageTools(message, chat) {
  const react = (emoji) => post('api/react', JSON.stringify({ chat: chat.id, message: message.id, emoji }));
  return element('div', { className: 'tools' },
    element('button', { title: 'Reply', 'aria-label': 'Reply', onclick: () => { answered = message; showAttached(); byId('reply').focus(); } }, '↩'),
    ...(look.emojis ?? usualEmojis).map((emoji) => element('button', { title: message.isRcs ? 'React' : 'React, goes out as a text', onclick: () => react(emoji) }, emoji)));
}

// ---- The phone's look

const colorNames = { background: '--back', surface: '--card', text: '--text', dim: '--dim', line: '--line', accent: '--accent', onAccent: '--on-accent', bar: '--bar', onBar: '--on-bar', radius: '--radius', tile: '--tile' };

async function loadLook() {
  look = await get('api/look');
  const root = document.documentElement.style;
  for (const [name, variable] of Object.entries(colorNames)) {
    if (look[name]) root.setProperty(variable, look[name]);
    else root.removeProperty(variable);
  }
  root.setProperty('color-scheme', look.background ? (look.isLight ? 'light' : 'dark') : 'light dark');
  const isLight = look.background ? look.isLight : matchMedia('(prefers-color-scheme: light)').matches;
  const hasWhiteText = (look.onBar ?? '#ffffff') === '#ffffff';
  document.documentElement.classList.toggle('tiles', !!look.tile);
  document.documentElement.classList.toggle('tails', !!look.hasTail);
  document.documentElement.classList.toggle('soft', hasWhiteText !== isLight);
}

function colorThread(chat) {
  views.thread.style.setProperty('--in', chat.look?.in ?? 'var(--accent)');
  views.thread.style.setProperty('--in-text', chat.look?.inText ?? 'var(--on-accent)');
  views.thread.style.setProperty('--mine', chat.look?.out ?? 'var(--mine-usual)');
  views.thread.style.setProperty('--mine-text', chat.look?.outText ?? 'var(--text)');
}

/** The number of unread chats, in the title and on the icon in the taskbar. */
function showUnread(count) {
  const title = count ? `(${count}) MMR Messages` : 'MMR Messages';
  if (document.title === title) return;
  document.title = title;
  const image = new Image();
  image.onload = () => {
    const canvas = Object.assign(document.createElement('canvas'), { width: 64, height: 64 });
    const drawing = canvas.getContext('2d');
    drawing.drawImage(image, 0, 0, 64, 64);
    if (count) {
      drawing.fillStyle = '#e53935';
      drawing.beginPath();
      drawing.arc(43, 43, 21, 0, 7);
      drawing.fill();
      drawing.fillStyle = '#fff';
      drawing.font = `bold ${count > 9 ? 26 : 34}px sans-serif`;
      drawing.textAlign = 'center';
      drawing.textBaseline = 'middle';
      drawing.fillText(count > 99 ? '99' : count, 43, 45);
    }
    document.querySelector('link[rel=icon]').href = canvas.toDataURL();
  };
  image.src = 'icon.svg';
}

function openPicture(source) {
  byId('viewer').replaceChildren(element('img', { src: source, alt: 'Photo' }));
  byId('viewer').hidden = false;
}

// ---- Backup

function showBackup() {
  leaveChat();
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

function checkPart(state) {
  if (!state.lastBackupAt) return [];
  const run = async (event) => { event.target.disabled = true; event.target.textContent = 'Checking'; await post('api/check'); shownState = ''; await refresh(); };
  return [element('h3', {}, 'Is the backup fine?'),
    element('p', {}, state.checkProblem || (state.checkedAt ? `Yes. Checked ${exactOf(state.checkedAt)}: the messages open, and all ${state.checkedFiles.toLocaleString()} photos and files are there.` : 'It is checked once a month: that the messages open, and that no photo or file is missing.')),
    element('div', { className: 'buttons' }, button('Check now', run, 'quiet'),
      state.checkProblem.includes('gone from the backup') ? button("I know, don't tell me again", () => post('api/accept-loss'), 'quiet') : null)];
}

function openById(chatId) {
  const chat = chats.find((one) => one.id === chatId);
  if (chat && chat.id !== openChat?.id) showChat(chat).catch((error) => showNotice(error.message));
}

/** A message to new people went out: from now on it is a chat like any other. */
function followPlaced(now) {
  const waited = openChat && !openChat.id ? replies.concat(sentToNew).filter((one) => !one.chatId && String(one.people) === String(openChat.people)) : [];
  sentToNew = waited;
  placed = now;
  const chatId = waited.map((one) => placed[one.id]).find(Boolean);
  if (chatId) openById(chatId);
}
let sentToNew = [];

function showState(state) {
  showNotice(state.problem || state.checkProblem || (state.folder && !state.isFolderThere ? "The backup folder can't be reached. Is the drive connected?" : ''));
  if (state.messages !== messageCount) {
    messageCount = state.messages;
    loadChats().catch((error) => showNotice(error.message));
  }
  const hasNews = state.changes !== changes;
  const hasOtherReplies = JSON.stringify([state.replies, state.isPhoneHere]) !== JSON.stringify([replies, isPhoneHere]);
  const isFirst = changes < 0;
  const couldDoAll = canDoAll;
  ({ changes, replies, isPhoneHere, canDoAll } = state);
  showUnread(state.unread);
  followPlaced(state.placed);
  if (wantedCount >= 0 && state.wanted.count > wantedCount) openById(state.wanted.chatId);
  wantedCount = state.wanted.count;
  canReply = Boolean(state.phone) && state.hadPhone;
  if (couldDoAll !== canDoAll && openChat?.id && !views.thread.hidden) { views.thread.replaceChildren(); drawThread(openChat); }
  if (hasNews || isFirst) loadLook().catch((error) => showNotice(error.message));
  if (hasNews && !isFirst) {
    loadChats().catch((error) => showNotice(error.message));
    loadNewest().catch((error) => showNotice(error.message));
  } else if (hasOtherReplies && openChat && !views.thread.hidden) drawThread(openChat);
  showComposer();
  const { changes: _, replies: _replies, placed: _placed, wanted: _wanted, unread: _unread, freeBytes: _free, ...backupState } = state;
  const described = JSON.stringify(backupState);
  if (described === shownState) return; // keeps the focus and the selection
  shownState = described;
  views.backup.replaceChildren(element('div', {}, ...folderPart(state), ...phonePart(state),
    ...(state.phone ? [element('h3', {}, 'Reply from here'),
      element('p', {}, state.isPhoneHere ? 'Your phone is connected. What you write in a chat goes out from it.' : "Your phone isn't connected. On the phone: Settings > Backup > Reply from the Computer."),
      element('p', {}, 'To use it away from home, a tunnel such as Cloudflare Tunnel has to lead to http://localhost:47822 on this computer.')] : []),
    ...(state.phone ? [element('h3', {}, 'Alerts on this computer'),
      element('p', {}, 'For new messages, while Reply from the Computer is on. Chats that are muted or quiet on your phone stay quiet here too.'),
      element('div', { className: 'buttons' }, ...[['', 'Name and message'], ['name', 'Only the name'], ['off', 'Off']].map(([way, text]) =>
        button(text, () => post('api/alerts', way), state.alerts === way ? '' : 'quiet')))] : []),
    ...checkPart(state),
    element('h3', {}, 'Start with Windows'),
    element('p', {}, state.startsByItself ? 'On. It waits in the background, without a window.' : 'Off. Backups only work while this program runs.'),
    element('div', { className: 'buttons' }, button(state.startsByItself ? 'Turn off' : 'Turn on', () => post('api/startup', state.startsByItself ? 'off' : 'on'), state.startsByItself ? 'quiet' : '')),
    element('h3', {}, 'Good to know'),
    element('p', {}, 'Locked and blocked chats are not shown here or in the readable pages, but the copies hold them, so they can be restored. Chats set to "Don\'t sync" on the phone are left out completely. Nothing here has a password: anyone who can open the folder can read it.')));
}

async function refresh() {
  try {
    const isLooking = openChat?.id && isNearEnd && !views.thread.hidden && document.hasFocus();
    showState(await get(`api/state?looking=${isLooking ? encodeURIComponent(openChat.id) : ''}`));
  } catch {
    showNotice('The program was closed. Start MMR Messages again.');
  }
}

byId('openBackup').addEventListener('click', showBackup);
byId('viewer').addEventListener('click', () => { byId('viewer').hidden = true; });
document.addEventListener('keydown', (event) => { if (event.key === 'Escape') byId('viewer').hidden = true; });
// The end stays in view when the thread gets smaller, such as when a file is added below it.
new ResizeObserver(() => { if (isAtNewest && isNearEnd) views.thread.scrollTop = views.thread.scrollHeight; }).observe(views.thread);
views.thread.addEventListener('scroll', () => {
  isNearEnd = views.thread.scrollHeight - views.thread.scrollTop - views.thread.clientHeight < 60;
  if (isNearEnd) noteRead();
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
window.addEventListener('focus', () => { refresh(); noteRead(); });

byId('startChat').addEventListener('click', () => showNewChat().catch((error) => showNotice(error.message)));
byId('who').addEventListener('input', showMatches);
byId('who').addEventListener('keydown', (event) => {
  if (event.key === 'Enter') byId('matches').querySelector('button')?.click();
  if (event.key === 'Backspace' && !byId('who').value && people.length) { people.pop(); showMatches(); }
});
byId('attach').addEventListener('click', () => byId('picker').click());
byId('picker').addEventListener('change', () => { addFiles([...byId('picker').files]); byId('picker').value = ''; });
document.addEventListener('paste', (event) => {
  const files = [...(event.clipboardData?.files ?? [])];
  if (!files.length || !canAttach()) return;
  event.preventDefault();
  addFiles(files);
});
document.addEventListener('dragover', (event) => {
  event.preventDefault(); // also keeps a file dropped next to the chat from opening in its place
  byId('drop').hidden = !canAttach() || !event.dataTransfer.types.includes('Files');
});
document.addEventListener('dragleave', (event) => { if (!event.relatedTarget) byId('drop').hidden = true; });
document.addEventListener('drop', (event) => {
  event.preventDefault();
  byId('drop').hidden = true;
  addFiles([...event.dataTransfer.files]);
});

byId('reply').addEventListener('input', showComposer);
byId('reply').addEventListener('keydown', (event) => {
  if (event.key !== 'Enter' || event.shiftKey || event.isComposing) return;
  event.preventDefault();
  sendReply();
});
byId('send').addEventListener('click', sendReply);
