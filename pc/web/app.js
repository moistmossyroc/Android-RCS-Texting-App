'use strict';

const byId = (id) => document.getElementById(id);
const views = { thread: byId('thread'), backup: byId('backup') };
let chats = [];
let openChat = null;
let oldest = null; // where the next older messages start, null when all are shown
let isLoading = false;
let shownState = '';
let messageCount = -1;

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
  if (!response.ok) return showNotice(await response.text());
  showState(await response.json());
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
  openChat = chat;
  byId('chatName').textContent = chat.name;
  views.thread.replaceChildren();
  showView('thread');
  if (!byId('search').value.trim()) showChats();
  // A search result opens with it as the last message, so what came before it is in view.
  oldest = target ? { sentAt: target.sentAt, id: `${target.id}\uffff` } : { sentAt: '', id: '' };
  await loadOlder();
  if (target) {
    views.thread.lastElementChild?.classList.add('found');
    views.thread.append(element('p', { className: 'system' }, element('button', { className: 'quiet', onclick: () => showChat(chat) }, 'Go to the newest messages')));
  }
  views.thread.scrollTop = views.thread.scrollHeight;
}

async function loadOlder() {
  if (isLoading || !oldest || !openChat) return;
  isLoading = true;
  try {
    const chat = openChat;
    const messages = await get(`api/messages?chat=${encodeURIComponent(chat.id)}&before=${oldest.sentAt}&beforeId=${encodeURIComponent(oldest.id)}`);
    if (chat !== openChat) return;
    oldest = messages.length ? messages[0] : null;
    const rows = [];
    let day = '';
    for (const message of messages) {
      if (dayOf(message.sentAt) !== day) {
        day = dayOf(message.sentAt);
        rows.push(element('p', { className: 'day' }, day));
      }
      rows.push(messageRow(message, chat));
    }
    const thread = views.thread;
    const fromEnd = thread.scrollHeight - thread.scrollTop;
    if (thread.firstElementChild?.className === 'day' && thread.firstElementChild.textContent === day) thread.firstElementChild.remove();
    thread.prepend(...rows);
    thread.scrollTop = thread.scrollHeight - fromEnd;
  } finally {
    isLoading = false;
  }
}

function fileView(file) {
  if (!file.path) return element('small', {}, "A file the phone didn't have");
  const source = `media/${encodeURIComponent(file.path)}`;
  const link = () => element('a', { className: 'bubble', href: source, download: file.name || file.path }, file.name || 'File');
  switch (file.mime.split('/')[0]) {
    case 'image': {
      const image = element('img', { src: source, alt: 'Photo', loading: 'lazy', onclick: () => openPicture(source) });
      image.addEventListener('error', () => image.replaceWith(link())); // a kind of picture browsers can't show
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
      element('p', {}, state.folder ? 'You type a code once. After that the phone sends what is new each day, on Wi-Fi.' : 'Pick a folder first.'),
      element('div', { className: 'buttons' }, state.folder ? button('Show the code', () => post('api/pair')) : null)];
  }
  const { done, total, isPaused } = state.progress;
  return [element('h3', {}, state.phone),
    element('p', {}, state.lastBackupAt ? `Last backup ${exactOf(state.lastBackupAt)}. ${state.messages.toLocaleString()} messages.` : 'Connected. No complete backup yet.'),
    ...(total ? [element('progress', { max: total, value: done }), element('p', {}, `${isPaused ? "Paused at" : "Receiving"} file ${done.toLocaleString()} of ${total.toLocaleString()}.${isPaused ? " It goes on when the phone is back on Wi-Fi." : ""}`)] : []),
    element('div', { className: 'buttons' }, button('Connect another phone', () => post('api/pair'), 'quiet'), button('Disconnect', () => post('api/unpair'), 'quiet'))];
}

function showState(state) {
  showNotice(state.problem || (state.folder && !state.isFolderThere ? "The backup folder can't be reached. Is the drive connected?" : ''));
  if (state.messages !== messageCount) {
    messageCount = state.messages;
    loadChats().catch((error) => showNotice(error.message));
  }
  const described = JSON.stringify(state);
  if (described === shownState) return; // keeps the focus and the selection
  shownState = described;
  views.backup.replaceChildren(element('div', {}, ...folderPart(state), ...phonePart(state),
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
views.thread.addEventListener('scroll', () => { if (views.thread.scrollTop < 600) loadOlder().catch((error) => showNotice(error.message)); });
let searchTimer = 0;
byId('search').addEventListener('input', () => { clearTimeout(searchTimer); searchTimer = setTimeout(() => search().catch((error) => showNotice(error.message)), 250); });

refresh().then(() => {
  const state = JSON.parse(shownState || '{}');
  if (!state.folder || !state.phone) showBackup();
  else views.thread.replaceChildren(element('p', { className: 'empty' }, 'Pick a chat'));
});
setInterval(refresh, 3000);
