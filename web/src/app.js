import { initializeApp } from 'firebase/app';
import { browserLocalPersistence, connectAuthEmulator, getAuth, GoogleAuthProvider, onAuthStateChanged,
  setPersistence, signInWithPopup, signOut } from 'firebase/auth';
import { addDoc, arrayUnion, collection, connectFirestoreEmulator, deleteDoc, deleteField, doc, FieldPath, getDoc,
  initializeFirestore, onSnapshot, persistentLocalCache, persistentMultipleTabManager, query, runTransaction,
  serverTimestamp, setDoc, updateDoc, where } from 'firebase/firestore';
import { createAppearance } from './appearance.js';
import { deviceZone, localDateTime, nextAlarm, nextUsingSameTime, offsetLabel, recipient, weekdays, wallTime, zoneOf } from './schedule.js';

const $ = id => document.getElementById(id);
const main = $('main');
const dialog = $('dialog');
const codePattern = /^[\w-]{32}$/;
const design = __ANDROID_DESIGN__;
const appearance = createAppearance(design);
const views = { today: ['Сегодня', 'today'], alarms: ['Будильники', 'alarm'],
  notes: ['Заметки', 'notes'], settings: ['Настройки', 'settings'] };
const groupSwitch = $('group-switch');
const groupSelect = $('groups');
const manageGroup = $('manage');
const timeLabel = new Intl.DateTimeFormat('ru', { hour: '2-digit', minute: '2-digit' });
const dateLabel = new Intl.DateTimeFormat('ru', { day: 'numeric', month: 'short' });
const fullDate = new Intl.DateTimeFormat('ru', { weekday: 'long', day: 'numeric', month: 'long' });

const config = globalThis.RYADOM_FIREBASE;
const localEmulators = ['localhost', '127.0.0.1'].includes(location.hostname)
  && new URLSearchParams(location.search).has('emulator');
const firebase = initializeApp(localEmulators ? {
  projectId: 'demo-ryadom', apiKey: 'demo-api-key', authDomain: 'demo-ryadom.firebaseapp.com'
} : config);
const auth = getAuth(firebase);
const db = initializeFirestore(firebase, {
  localCache: persistentLocalCache({ tabManager: persistentMultipleTabManager() })
});
if (localEmulators) {
  connectAuthEmulator(auth, 'http://127.0.0.1:9099', { disableWarnings: true });
  connectFirestoreEmulator(db, '127.0.0.1', 8080);
}

let user, roomId = '', room, groupSubscription;
let groups = [], profiles = new Map(), folders = [], notes = [], alarms = [], presets = [], roomSubscriptions = [];
const applyingPresets = new Set();
const sendingWake = new Set();
let lastWake = '';
let view = 'today', search = '', folder = '*', archived = false;
let alarmFilter = 'all', alarmRecipient = 'both', chosenMember = '';
let notificationWorker, toastTimer, lastNotificationCheck = Date.now();
let fired = new Map();

function node(tag, className, content) {
  const element = document.createElement(tag);
  if (className) element.className = className;
  if (content != null) element.textContent = content;
  return element;
}
function button(label, action, style = '') {
  const result = node('button', 'button ' + style, label);
  result.type = 'button';
  result.addEventListener('click', () => action(result));
  return result;
}
function icon(name) {
  const make = tag => document.createElementNS('http://www.w3.org/2000/svg', tag);
  const svg = make('svg');
  const source = design.icons[name];
  svg.setAttribute('viewBox', source.viewBox);
  svg.setAttribute('aria-hidden', 'true');
  svg.setAttribute('class', 'icon');
  for (const data of source.paths) {
    const path = make('path');
    path.setAttribute('d', data.pathData);
    path.setAttribute('fill', data.fillColor && !data.fillColor.includes('transparent') ? 'currentColor' : 'none');
    if (data.strokeColor) path.setAttribute('stroke', 'currentColor');
    if (data.strokeWidth) path.setAttribute('stroke-width', data.strokeWidth);
    if (data.strokeLineCap) path.setAttribute('stroke-linecap', data.strokeLineCap);
    if (data.strokeLineJoin) path.setAttribute('stroke-linejoin', data.strokeLineJoin);
    svg.append(path);
  }
  return svg;
}
function iconButton(glyph, label, action, style = '') {
  const control = button('', action, 'icon-button ' + style);
  control.setAttribute('aria-label', label);
  control.title = label;
  control.append(icon(glyph));
  return control;
}
const guestSettings = iconButton('settings', 'Настройки', () => navigate('settings'), 'close-button');
const guestClose = iconButton('close', 'Закрыть настройки', () => navigate('today'), 'close-button');
guestSettings.hidden = guestClose.hidden = true;
$('account').before(guestSettings, guestClose);
const wakeButton = button('Разбудить', showWakePicker, 'wake-button');
wakeButton.prepend(icon('wake'));
wakeButton.hidden = true;
wakeButton.setAttribute('aria-haspopup', 'dialog');
$('account').before(wakeButton);
$('brand').prepend(icon('brand'));
$('brand').addEventListener('click', event => {
  event.preventDefault();
  navigate('today');
});
window.addEventListener('ryadom-appearance-change', render);

function toast(message) {
  const element = $('toast');
  (dialog.open ? dialog : document.body).append(element);
  element.textContent = message;
  element.hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => element.hidden = true, 6500);
}
function report(error, fallback = 'Не удалось выполнить действие. Проверьте интернет и доступ к группе.') {
  if (error.code === 'auth/unauthorized-domain') toast('Этот адрес пока не разрешён в Firebase. Сообщите владельцу сайта.');
  else if (error.code === 'auth/operation-not-allowed') toast('Вход через Google ещё не включён в Firebase.');
  else if (error.code === 'auth/popup-blocked') toast('Разрешите всплывающее окно входа в браузере.');
  else if (error.code !== 'auth/popup-closed-by-user' && error.code !== 'auth/cancelled-popup-request') toast(fallback);
}
function action(work, message, fallback) {
  return async trigger => {
    if (trigger) trigger.disabled = true;
    try {
      await work();
      if (message) toast(message);
    } catch (error) { report(error, fallback); }
    finally { if (trigger) trigger.disabled = false; }
  };
}
const roomDoc = id => doc(db, 'rooms', id || roomId);
const collectionIn = name => collection(roomDoc(), name);
const memberName = id => profiles.get(id)?.name || (id === user?.uid ? 'Вы' :
  room.members.includes(id) ? 'Участник ' + (room.members.indexOf(id) + 1) : 'Участник');
const formValue = (form, name) => form.elements.namedItem(name).value;
const dataRows = snapshot => snapshot.docs.map(item => ({ ...item.data(), id: item.id }));
const rememberedRoom = () => localStorage.getItem('ryadom-room/' + user.uid);
const activities = () => [...alarms, ...(room?.alarmAt > 0 ? [{
  id: 'legacy', title: 'Общий будильник', at: room.alarmAt, version: room.alarmVersion, target: 'both', enabled: true
}] : [])];
const scheduleForMe = alarm => ['both', user.uid].includes(recipient(alarm, room.members));

function updateConnection() {
  $('connection').textContent = navigator.onLine ? '' : 'Нет сети';
}
window.addEventListener('online', updateConnection);
window.addEventListener('offline', updateConnection);
updateConnection();

function rememberGroup(id) {
  if (id) localStorage.setItem('ryadom-room/' + user.uid, id);
  else localStorage.removeItem('ryadom-room/' + user.uid);
}
function clearRoom() {
  roomSubscriptions.forEach(stop => stop());
  roomSubscriptions = [];
  room = null;
  roomId = '';
  profiles = new Map();
  folders = [];
  notes = [];
  alarms = [];
  presets = [];
  lastWake = '';
  applyingPresets.clear();
  sendingWake.clear();
  folder = '*';
  archived = false;
  alarmFilter = 'all';
  alarmRecipient = 'both';
  chosenMember = '';
  fired = new Map();
}
function openRoom(id, remember = true) {
  if (id === roomId) return;
  clearRoom();
  roomId = id;
  if (remember) rememberGroup(id);
  updateGroups();
  render();
  roomSubscriptions.push(onSnapshot(roomDoc(id), { includeMetadataChanges: true }, snapshot => {
    if (id !== roomId) return;
    if (!snapshot.exists()) return;
    if (!room && snapshot.metadata.fromCache && !snapshot.metadata.hasPendingWrites) return;
    room = snapshot.data();
    render();
  }, error => {
    if (id !== roomId) return;
    clearRoom();
    rememberGroup('');
    updateGroups();
    render();
    report(error, 'Не удалось открыть группу. Проверьте код приглашения.');
  }));
  for (const [name, update] of [
    ['profiles', snapshot => profiles = new Map(dataRows(snapshot).map(profile => [profile.id, profile]))],
    ['folders', snapshot => folders = dataRows(snapshot).sort((a, b) => a.name.localeCompare(b.name, 'ru'))],
    ['notes', snapshot => notes = dataRows(snapshot).sort((a, b) => (b.updated?.toMillis() ?? 0) - (a.updated?.toMillis() ?? 0))],
    ['schedules', snapshot => alarms = dataRows(snapshot)],
    ['alarmPresets', snapshot => presets = dataRows(snapshot)]
  ]) {
    roomSubscriptions.push(onSnapshot(collectionIn(name), snapshot => {
      if (id !== roomId) return;
      update(snapshot);
      render();
    }, error => { if (id === roomId) report(error); }));
  }
  roomSubscriptions.push(onSnapshot(doc(roomDoc(id), 'wakeRequests', user.uid),
    { includeMetadataChanges: true }, snapshot => {
      if (id === roomId && !snapshot.metadata.fromCache && !snapshot.metadata.hasPendingWrites) {
        receiveWake(id, snapshot.data()).catch(() => {});
      }
    }, () => {}));
}
function updateGroups() {
  const select = groupSelect;
  const known = [...groups];
  if (roomId && !known.includes(roomId)) known.unshift(roomId);
  select.replaceChildren();
  if (!known.length) select.append(new Option('Нет пространства', ''));
  for (const [index, id] of known.entries()) select.append(new Option('Группа ' + (index + 1), id));
  select.append(new Option('Создать или войти по коду', 'add'));
  if (roomId) select.value = roomId;
  manageGroup.disabled = !room;
}
groupSelect.addEventListener('change', event => {
  if (event.target.value === 'add') {
    updateGroups();
    groupDialog();
  } else if (codePattern.test(event.target.value)) openRoom(event.target.value);
});

async function signIn(trigger) {
  await action(() => signInWithPopup(auth, new GoogleAuthProvider()), undefined, 'Не удалось войти через Google.')(trigger);
}
$('google').addEventListener('click', () => signIn($('google')));
setPersistence(auth, browserLocalPersistence).then(() => $('google').disabled = false)
  .catch(error => report(error, 'Разрешите сайту хранить сеанс в браузере.'));

onAuthStateChanged(auth, current => {
  if (current?.uid === user?.uid && current && user) return;
  groupSubscription?.();
  groupSubscription = null;
  clearRoom();
  user = current;
  groups = [];
  if (!user) {
    view = 'today';
    render();
    return;
  }
  const saved = rememberedRoom();
  if (saved && codePattern.test(saved)) openRoom(saved, false);
  groupSubscription = onSnapshot(query(collection(db, 'rooms'), where('members', 'array-contains', user.uid)), snapshot => {
    groups = snapshot.docs.map(group => group.id);
    if (!roomId && groups.length) openRoom(groups[0], false);
    updateGroups();
  }, error => {
    if (error.code !== 'permission-denied') report(error);
    updateGroups();
  });
  updateGroups();
  render();
});

dialog.addEventListener('close', () => {
  if (!dialog.open) document.body.append($('toast'));
});

function confirmDelete(message) {
  const prompt = node('dialog', 'confirmation');
  prompt.setAttribute('aria-label', message);
  const cancel = button('Отмена', () => prompt.close());
  const remove = button('Удалить', () => prompt.close('delete'), 'danger solid');
  const controls = node('div', 'actions');
  controls.append(cancel, remove);
  prompt.append(node('h2', '', message), controls);
  document.body.append(prompt);
  prompt.showModal();
  return new Promise(resolve => prompt.addEventListener('close', () => {
    prompt.remove();
    resolve(prompt.returnValue === 'delete');
  }, { once: true }));
}

function showDialog(title, draw, save) {
  document.body.append($('toast'));
  dialog.replaceChildren();
  dialog.scrollTop = 0;
  dialog.className = save?.layout || '';
  const heading = node('h2', '', title);
  heading.id = 'dialog-title';
  const form = node('form', 'fields');
  const top = node('div', 'editor-top');
  top.append(heading, iconButton('close', 'Закрыть', () => dialog.close(), 'close-button'));
  form.append(top);
  draw(form);
  const controls = node('div', 'actions');

  if (save) {
    const submit = node('button', 'button primary', save.label || 'Сохранить');
    submit.type = 'submit';
    const errorText = node('p', 'form-error');
    errorText.hidden = true;
    errorText.setAttribute('role', 'alert');
    form.append(errorText);
    controls.append(submit);
    form.addEventListener('submit', async event => {
      event.preventDefault();
      if (submit.disabled) return;
      submit.disabled = true;
      errorText.hidden = true;
      try { await save.run(form, event.submitter); if (form.isConnected) dialog.close(); }
      catch (error) {
        errorText.textContent = error.messageCode || save.error || 'Не удалось сохранить. Проверьте интернет и доступ к группе.';
        errorText.hidden = false;
        errorText.scrollIntoView({ block: 'nearest' });
      }
      finally { submit.disabled = false; }
    });
  }
  if (save) form.append(controls);
  dialog.append(form);
  if (!dialog.open) dialog.showModal();
  top.querySelector('button').focus({ preventScroll: true });
}
function field(parent, label, name, value, options = {}) {
  const wrapper = node('label', 'field');
  const input = node(options.multiline ? 'textarea' : 'input');
  if (!options.multiline) input.type = options.type || 'text';
  input.name = name;
  input.value = value ?? '';
  input.required = !!options.required;
  if (options.max) input.maxLength = options.max;
  if (options.pattern) input.pattern = options.pattern;
  wrapper.append(node('span', 'label', label), input);
  parent.append(wrapper);
  return input;
}
function choice(parent, label, name, options, value) {
  const wrapper = node('label', 'field');
  const input = node('select');
  input.name = name;
  options.forEach(([key, text]) => input.append(new Option(text, key)));
  input.value = value;
  wrapper.append(node('span', 'label', label), input);
  parent.append(wrapper);
  return input;
}
function problem(text) { return Object.assign(new Error(text), { messageCode: text }); }

async function seedProfile(group) {
  const reference = doc(roomDoc(group), 'profiles', user.uid);
  if ((await getDoc(reference)).exists()) return;
  try {
    await runTransaction(db, async transaction => {
      if (!(await transaction.get(reference)).exists()) transaction.set(reference, {
        name: (user.displayName || 'Участник').trim().slice(0, 40) || 'Участник', avatar: '●', photo: ''
      });
    });
  } catch { toast('Группа открыта. Имя профиля можно добавить позже.'); }
}
function groupDialog() {
  showDialog('Группы', form => {
    field(form, 'Код приглашения', 'code', '', { max: 32, pattern: '[A-Za-z0-9_\\-]{32}', required: true });
    const create = node('button', 'button', 'Создать новую группу');
    create.type = 'submit';
    create.value = 'create';
    create.formNoValidate = true;
    form.append(create);
  }, {
    label: 'Войти по коду',
    error: 'Не удалось открыть группу. Проверьте код приглашения и доступ.',
    run: async (form, submitter) => {
      let id = formValue(form, 'code').trim();
      if (submitter?.value === 'create') {
        id = btoa(String.fromCharCode(...crypto.getRandomValues(new Uint8Array(24)))).replace(/\+/g, '-').replace(/\//g, '_');
        await setDoc(roomDoc(id), { members: [user.uid], alarmAt: 0, alarmVersion: '' });
      } else {
        if (!codePattern.test(id)) throw problem('Проверьте код приглашения.');
        let existing;
        try { existing = await getDoc(roomDoc(id)); } catch (error) { if (error.code !== 'permission-denied') throw error; }
        if (!existing?.exists()) await updateDoc(roomDoc(id), { members: arrayUnion(user.uid) });
      }
      openRoom(id);
      await seedProfile(id);
    }
  });
}
manageGroup.addEventListener('click', () => {
  if (!room) return;
  showDialog('Участники', form => {
    const participants = node('ul', 'people');
    room.members.forEach(uid => participants.append(personRow(uid, false)));
    form.append(participants);
    const code = field(form, 'Код приглашения', 'code', roomId);
    code.readOnly = true;
    form.append(button('Скопировать приглашение', action(async () => navigator.clipboard.writeText(roomId), 'Код скопирован.')));
    form.append(button('Открыть другую группу', groupDialog, 'quiet'));
  });
});
$('account').addEventListener('click', openProfile);
function openProfile() {
  showDialog('Мой профиль', form => {
  form.append(node('p', '', user.email || user.displayName || 'Google'));
  if (room) form.append(button('Изменить имя в группе', () => showDialog('Имя в группе', inner => {
    field(inner, 'Имя', 'name', profiles.get(user.uid)?.name || user.displayName, { max: 40, required: true });
  }, { run: async inner => {
    const name = formValue(inner, 'name').trim();
    if (!name) throw problem('Введите имя.');
    await setDoc(doc(collectionIn('profiles'), user.uid), { name, avatar: profiles.get(user.uid)?.avatar || '●' }, { merge: true });
  } })));
  form.append(button('Уведомления в браузере', enableNotifications, 'quiet'));
  form.append(button('Выйти', action(async () => { await signOut(auth); dialog.close(); }), 'danger'));
  });
}

function header(title, addLabel, add) {
  const heading = node('h1', '', title);
  if (!add) {
    main.append(heading);
    return;
  }
  const row = node('div', 'page-heading');
  row.append(heading, iconButton('add', addLabel, add, 'page-add primary'));
  main.append(row);
}

function addSection(title, label, add) {
  const area = node('section', 'section stack');
  const heading = node('div', 'heading section-heading');
  heading.append(node('h2', '', title));
  if (add) heading.append(iconButton('add', label, add, 'section-add'));
  area.append(heading);
  main.append(area);
  return area;
}

function placeholder(text) {
  return node('p', 'secondary empty', text);
}

function navigate(destination) {
  view = destination;
  render();
  window.scrollTo(0, 0);
}

const tabs = Object.fromEntries(Object.entries(views).map(([id, [label, symbol]]) => {
  const tab = button('', () => navigate(id));
  tab.className = 'nav-button';
  tab.append(icon(symbol), node('span', '', label));
  $('tabs').append(tab);
  return [id, tab];
}));

function render() {
  const signInRequired = !user && view !== 'settings';
  $('tabs').hidden = !user;
  guestSettings.hidden = !signInRequired;
  guestClose.hidden = !!user || view !== 'settings';
  $('gate').hidden = !signInRequired;
  $('layout').hidden = signInRequired;
  for (const [id, tab] of Object.entries(tabs)) {
    if (id === view) tab.setAttribute('aria-current', 'page');
    else tab.removeAttribute('aria-current');
  }
  wakeButton.hidden = !room || !user || !room.members.some(id => id !== user.uid);
  const profile = $('account');
  profile.hidden = !user;
  if (user) {
    const current = profiles.get(user.uid);
    const photo = current?.photo;
    const image = profile.querySelector('img');
    if (photo && /^[A-Za-z0-9+/=]+$/.test(photo)) {
      const source = 'data:image/jpeg;base64,' + photo;
      if (image?.getAttribute('src') !== source) {
        const avatar = node('img');
        avatar.src = source;
        avatar.alt = '';
        profile.replaceChildren(avatar);
      }
    } else {
      profile.textContent = avatarLabel(current, user.displayName || user.email || 'Я');
    }
  }
  manageGroup.disabled = !room;
  // Firestore can refresh the entire list twice: for the local write and the server timestamp.
  // Read the current offset on every refresh, rather than scrolling back to an old tap position.
  const noteScroll = user && room && (view === 'notes' || view === 'today')
    && main.querySelector('.note-card') ? window.scrollY : 0;
  const focusedSearch = document.activeElement?.id === 'search';
  const selection = focusedSearch ? document.activeElement.selectionStart : 0;
  main.replaceChildren();
  if (signInRequired) return;
  if (view === 'settings') {
    renderSettings();
    return;
  }
  if (!room) {
    header(roomId ? 'Загрузка пространства…' : 'Общее пространство');
    if (roomId) return;
    const panel = node('div', 'card stack');
    panel.append(node('p', 'secondary', 'Создайте пространство для группы или введите код приглашения.'),
      button('Создать пространство или войти', groupDialog, 'primary'));
    main.append(panel);
    return;
  }
  if (view === 'notes') renderNotes();
  else if (view === 'alarms') renderAlarms();
  else renderToday();
  if (focusedSearch && $('search')) {
    $('search').focus({ preventScroll: true });
    $('search').setSelectionRange(selection, selection);
  }
  if (noteScroll > 0) window.scrollTo({ top: noteScroll, behavior: 'instant' });
}

function appearanceChoice(field, label, options, selected) {
  const setting = button('', () => showDialog(label, form => {
    const choices = node('div', 'setting-options');
    choices.append(...options.map(([index, name]) => {
      const option = button('', () => {
        appearance.set(field, index);
        dialog.close();
        render();
      }, 'setting-option');
      const check = node('span', 'selection-check', index === selected ? '✓' : '');
      check.setAttribute('aria-hidden', 'true');
      option.append(check, node('span', '', name));
      option.setAttribute('aria-pressed', String(index === selected));
      return option;
    }));
    form.append(choices);
  }), 'setting');
  const name = options.find(([index]) => index === selected)?.[1];
  setting.append(node('span', '', label), node('span', 'setting-value', name));
  return setting;
}

function renderSettings() {
  header('Настройки');
  if (user) {
    const account = node('section', 'card settings-card');
    account.append(node('h2', '', 'Аккаунт'), node('p', '', user.email || user.displayName || 'Google'),
      button('Мой профиль', openProfile));
    main.append(account);
  }
  const look = node('section', 'card settings-card');
  look.append(node('h2', '', 'Оформление'));
  const { style, mode, accent } = appearance.current;
  look.append(appearanceChoice('style', 'Стиль', design.order.map(index => [index, design.styles[index].name]), style),
    appearanceChoice('mode', 'Тема', design.modes.map((name, index) => [index, name]), mode));
  if (style !== 5) look.append(appearanceChoice('accent', 'Акцент', design.accents.map((name, index) => [index, name]), accent));
  main.append(look);
  if (!user) return;
  const alerts = node('section', 'card settings-card');
  alerts.append(node('h2', '', 'Уведомления'),
    button('Уведомления в браузере', enableNotifications),
    node('p', 'secondary', 'Уведомления приходят, пока сайт открыт.'));
  main.append(alerts);
  const space = node('section', 'card settings-card');
  groupSwitch.hidden = false;
  space.append(groupSwitch);
  main.append(space);
}

function renderToday() {
  const now = Date.now();
  const date = fullDate.format(now);
  main.append(node('p', 'screen-date secondary', date[0].toUpperCase() + date.slice(1)));
  header('Сегодня');

  const alarms = activities();
  let nearest;
  for (const alarm of alarms) {
    if (!scheduleForMe(alarm)) continue;
    const at = nextAlarm(alarm, now);
    if (at && (!nearest || at < nearest.at)) nearest = { alarm, at };
  }
  if (nearest) main.append(alarmCard(nearest.alarm, true, nearest.at));
  else {
    const empty = node('section', 'card empty-alarm');
    empty.append(node('h2', '', 'Ближайший будильник'),
      node('p', 'secondary', 'На ближайшее время ничего не запланировано'),
      button('Поставить будильник', () => editAlarm(), 'primary full'));
    main.append(empty);
  }
  const todayAlarms = alarms.filter(scheduleForMe).sort(byClockTime).slice(0, 3);
  if (todayAlarms.length) {
    const alarmSection = addSection('Будильники', 'Добавить будильник', () => editAlarm());
    todayAlarms.forEach(alarm => alarmSection.append(alarmCard(alarm)));
  }
  const section = addSection('Общие заметки', 'Добавить заметку', () => editNote());
  const start = new Date(now);
  start.setHours(0, 0, 0, 0);
  const end = new Date(start);
  end.setDate(end.getDate() + 1);
  const pending = notes.filter(note => !note.archived && note.dueAt >= +start && note.dueAt < +end)
    .sort((a, b) => a.dueAt - b.dueAt);
  const relevant = pending.length ? pending : notes.filter(note => !note.archived && !note.pinned).slice(0, 3);
  if (relevant.length) relevant.forEach(note => section.append(noteCard(note, false)));
  else section.append(placeholder('Заметок пока нет'));
  const pinned = notes.find(note => note.pinned && !note.archived);
  if (pinned) addSection('Закреплённое').append(noteCard(pinned, false));
}
function checklist(note) {
  return Object.entries(note.items || {}).filter(([, item]) => typeof item?.text === 'string')
    .sort(([a, x], [b, y]) => (x.position ?? 0) - (y.position ?? 0) || a.localeCompare(b));
}
function checkbox(label, checked, onChange) {
  const wrapper = node('label', 'check');
  const input = node('input');
  input.type = 'checkbox';
  input.checked = !!checked;
  input.addEventListener('change', event => onChange(event.target));
  wrapper.append(input, node('span', checked ? 'done' : '', label));
  return wrapper;
}
function noteReference(note) { return doc(collectionIn('notes'), note.id); }
function patchNote(note, fields) {
  return updateDoc(noteReference(note), { ...fields, updated: serverTimestamp() });
}
function noteCard(note, showItems = true) {
  const card = node('article', 'card note-card');
  const title = node('div', 'note-title');
  const complete = checkbox('', note.done, input => {
    patchNote(note, { done: input.checked }).catch(error => report(error));
  });
  complete.classList.add('note-complete');
  complete.firstChild.setAttribute('aria-label', 'Отметить заметку «' + note.text + '»');
  const edit = button(note.text, () => editNote(note), 'note-text' + (note.done ? ' done' : ''));
  title.append(complete, edit);
  if (showItems) title.append(iconButton('archive', note.archived ? 'Вернуть из архива' : 'В архив',
    action(() => patchNote(note, { archived: !note.archived })), 'note-archive'));
  card.append(title);
  if (/^[A-Za-z0-9+/=]+$/.test(note.image || '')) {
    const image = node('img', 'note-photo');
    image.loading = 'lazy';
    image.src = 'data:image/jpeg;base64,' + note.image;
    image.alt = 'Фото заметки';
    card.append(image);
  }
  const details = [note.tag, note.pinned ? 'Закреплено' : '', folders.find(item => item.id === note.folder)?.name,
    note.dueAt ? dateLabel.format(note.dueAt) + ' · ' + timeLabel.format(note.dueAt) : '',
    note.assignee && room.members.includes(note.assignee) ? memberName(note.assignee) : ''].filter(Boolean);
  if (note.author && room.members.includes(note.author)) details.push(memberName(note.author));
  if (details.length) card.append(node('p', 'secondary small', details.join(' · ')));
  const items = checklist(note);
  if (showItems) {
    for (const [id, item] of items) {
      card.append(checkbox(item.text, item.done, input => {
        updateDoc(noteReference(note), new FieldPath('items', id, 'done'), input.checked,
          new FieldPath('updated'), serverTimestamp()).catch(error => report(error));
      }));
    }
  } else if (items.length) {
    card.append(node('p', 'secondary small', 'Список · ' + items.filter(([, item]) => item.done).length + ' из ' + items.length));
  }
  return card;
}
function renderNotes() {
  header('Заметки', 'Добавить заметку', () => {
    if (archived) {
      archived = false;
      folder = '*';
      render();
    }
    editNote();
  });
  const bar = node('div', 'folder-bar');
  const folderChip = (label, id, inArchive = false) => {
    const chip = button(label, () => {
      folder = id;
      archived = inArchive;
      render();
    }, 'chip');
    chip.setAttribute('aria-pressed', String(archived === inArchive && (inArchive || folder === id)));
    return chip;
  };
  bar.append(folderChip('Все', '*'), folderChip('Без папки', ''),
    ...folders.map(item => folderChip(item.name, item.id)), folderChip('Архив', '*', true));
  const addFolder = iconButton('add', 'Папки', manageFolders, 'folder-add');
  bar.append(addFolder);
  main.append(bar);

  const searchField = node('input');
  searchField.id = 'search';
  searchField.type = 'search';
  searchField.placeholder = 'Найти заметку';
  searchField.setAttribute('aria-label', 'Найти заметку');
  searchField.value = search;
  const results = node('div', 'stack note-list');
  main.append(searchField, results);
  function update() {
    results.replaceChildren();
    const term = search.trim().toLocaleLowerCase('ru');
    const filtered = notes.filter(note => !!note.archived === archived && (folder === '*' || (note.folder || '') === folder) &&
      (!term || [note.text, note.tag, ...checklist(note).map(([, item]) => item.text)].some(value =>
        (value || '').toLocaleLowerCase('ru').includes(term))))
      .sort((a, b) => Number(!!b.pinned) - Number(!!a.pinned));
    if (filtered.length) filtered.forEach(note => results.append(noteCard(note)));
    else results.append(placeholder(term ? 'Ничего не найдено' : 'Здесь пока нет заметок'));
  }
  searchField.addEventListener('input', () => { search = searchField.value; update(); });
  update();
  const selected = bar.querySelector('[aria-pressed=true]');
  if (selected) bar.scrollLeft = Math.max(0, selected.offsetLeft - bar.offsetLeft - 10);
}
function manageFolders() {
  showDialog('Папки', form => {
    if (folders.length) {
      const listing = node('ul');
      folders.forEach(item => listing.append(node('li', '', item.name)));
      form.append(listing);
    }
    field(form, 'Название новой папки', 'name', '', { max: 40, required: true });
  }, { label: 'Создать папку', run: async form => {
    const name = formValue(form, 'name').trim();
    if (!name) throw problem('Введите название папки.');
    await addDoc(collectionIn('folders'), { name });
  } });
}
function editNote(note) {
  const oldItems = checklist(note || {});
  const initialDue = note?.dueAt ? localDateTime(note.dueAt) : '';
  const ownReminder = !note?.reminderOwner || note.reminderOwner === user.uid;
  showDialog(note ? 'Заметка' : 'Новая заметка', form => {
    choice(form, 'Папка', 'folder', [['', 'Без папки'], ...folders.map(item => [item.id, item.name])], note?.folder || (folder === '*' ? '' : folder));
    field(form, 'Текст заметки', 'text', note?.text, { multiline: true, max: 4000, required: true });
    field(form, 'Метка', 'tag', note?.tag, { max: 40 });
    field(form, 'Чек-лист · по одному пункту на строку', 'items', oldItems.map(([, item]) => item.text).join('\n'), { multiline: true });
    choice(form, 'Ответственный', 'assignee', [['', 'Без назначения'], ...room.members.map(id => [id, memberName(id)])],
      note?.assignee || '');
    const due = field(form, 'Срок', 'due', initialDue, { type: 'datetime-local' });
    due.disabled = !ownReminder && note?.reminder !== 'none';
    if (ownReminder) choice(form, 'Напоминание', 'reminder', [
      ['none', 'Без напоминания'], ['self', 'Мне'], ['other', 'Первому партнёру'], ['both', 'Всей группе']
    ], note?.reminder || 'none');
    const pin = checkbox('Закрепить', note?.pinned, () => {});
    pin.firstChild.name = 'pinned';
    form.append(pin);
    if (note) form.append(button('Удалить заметку', action(async () => {
      if (!await confirmDelete('Удалить заметку для всей группы?')) return;
      await deleteDoc(noteReference(note));
      dialog.close();
    }), 'danger'));
  }, { layout: 'note-editor', run: async form => {
    const text = formValue(form, 'text').trim();
    if (!text) throw problem('Введите текст заметки.');
    const fields = { text, tag: formValue(form, 'tag').trim(), folder: formValue(form, 'folder'),
      assignee: formValue(form, 'assignee'), pinned: form.elements.pinned.checked, updated: serverTimestamp() };
    const dueInput = form.elements.due;
    if (!dueInput.disabled && dueInput.value !== initialDue) fields.dueAt = wallTime(dueInput.value);
    if (ownReminder) {
      const next = formValue(form, 'reminder');
      if (next !== 'none' && !(fields.dueAt ?? note?.dueAt)) throw problem('Укажите время напоминания.');
      if (next !== (note?.reminder || 'none')) {
        fields.reminder = next;
        fields.reminderOwner = next === 'none' ? '' : user.uid;
      }
    }
    const lines = formValue(form, 'items').split(/\r?\n/).map(line => line.trim()).filter(Boolean);
    if (lines.length > 40 || lines.some(line => line.length > 160)) throw problem('До 40 пунктов, по 160 символов каждый.');
    if (!note) {
      fields.done = false;
      fields.author = user.uid;
      fields.items = Object.fromEntries(lines.map((line, position) => [crypto.randomUUID(), { text: line, done: false, position }]));
      await addDoc(collectionIn('notes'), fields);
      return;
    }
    const changes = Object.entries(fields).flatMap(([key, value]) => [new FieldPath(key), value]);
    const available = [...oldItems];
    lines.forEach((line, position) => {
      const index = available.findIndex(([, item]) => item.text === line);
      if (index < 0) {
        changes.push(new FieldPath('items', crypto.randomUUID()), { text: line, done: false, position });
      } else {
        const [[id, item]] = available.splice(index, 1);
        if (item.position !== position) changes.push(new FieldPath('items', id, 'position'), position);
      }
    });
    for (const [id] of available) changes.push(new FieldPath('items', id), deleteField());
    await updateDoc(noteReference(note), ...changes);
  } });
}

const wakeLifetime = 45000;
const presetLimit = 50;

function avatarLabel(profile, fallback) {
  if (profile?.avatar && profile.avatar !== '●') return profile.avatar;
  return Array.from(profile?.name?.trim() || fallback.trim() || 'Я')[0].toLocaleUpperCase('ru');
}

function personRow(id, wake) {
  const profile = profiles.get(id);
  const name = memberName(id);
  const row = node('li', 'member');
  if (/^[A-Za-z0-9+/=]+$/.test(profile?.photo || '')) {
    const avatar = node('img', 'avatar');
    avatar.src = 'data:image/jpeg;base64,' + profile.photo;
    avatar.alt = '';
    row.append(avatar);
  } else {
    const avatar = node('span', 'avatar', avatarLabel(profile, name));
    avatar.setAttribute('aria-hidden', 'true');
    row.append(avatar);
  }
  const info = node('div', 'person-info');
  info.append(node('strong', '', name));
  const now = Date.now();
  const zone = id === user.uid ? deviceZone() : profile?.zone;
  const offset = offsetLabel(now, zone);
  if (offset !== '—') info.append(node('small', 'secondary', localDateTime(now, zone).slice(11) + ' · ' + offset));
  row.append(info);
  if (wake) {
    const group = roomId;
    const send = button('Разбудить', () => {
      if (group !== roomId || !room?.members.includes(id)) {
        dialog.close();
        toast('Участник больше недоступен.');
        return;
      }
      dialog.close();
      sendWake(id);
    }, 'primary');
    send.setAttribute('aria-label', 'Разбудить · ' + name);
    send.disabled = sendingWake.has(group + '/' + id);
    row.append(send);
  }
  return row;
}

function showWakePicker() {
  if (!room) return;
  showDialog('Кого разбудить?', form => {
    const people = node('ul', 'people wake-list');
    for (const id of room.members) {
      if (id !== user.uid) people.append(personRow(id, true));
    }
    form.append(people);
  });
}

async function sendWake(id) {
  if (!room || user.uid === id || !room.members.includes(id)) return;
  const key = roomId + '/' + id;
  if (sendingWake.has(key)) return;
  sendingWake.add(key);
  const reference = doc(roomDoc(), 'wakeRequests', id);
  const sender = user.uid;
  const name = memberName(id);
  const nonce = crypto.randomUUID();
  try {
    // A write-only transaction cannot leave an offline request queued.
    await runTransaction(db, async transaction => {
      transaction.set(reference, { sender, nonce, sentAt: serverTimestamp() });
    });
    toast('Сигнал отправлен · ' + name);
  } catch {
    toast('Не удалось отправить сигнал. Проверьте сеть или повторите через 15 секунд.');
  } finally {
    sendingWake.delete(key);
    if (dialog.open && dialog.querySelector('.wake-list') && room) showWakePicker();
  }
}

async function receiveWake(id, request) {
  if (!request || !user || request.sender === user.uid || typeof request.nonce !== 'string') return;
  const elapsed = Date.now() - (request.sentAt?.toMillis() || 0);
  if (elapsed < -wakeLifetime || elapsed >= wakeLifetime || lastWake === request.nonce) return;
  const key = 'ryadom-wake/' + user.uid + '/' + id;
  lastWake = request.nonce;
  try {
    if (localStorage.getItem(key) === request.nonce) return;
    localStorage.setItem(key, request.nonce);
  } catch { /* The in-memory marker still prevents repeated notifications in this tab. */ }
  if (window.Notification?.permission === 'granted' && notificationWorker) {
    const worker = await notificationWorker;
    if (id !== roomId) return;
    if (worker) {
      try {
        await worker.showNotification('Вас будят', { body: 'Участник группы отправил сигнал.',
          icon: './icon-192.png', tag: 'wake-' + id + '-' + request.nonce });
        return;
      } catch { /* Keep the signal visible in the open site. */ }
    }
  }
  toast('Вас будят · участник группы отправил сигнал.');
}

const presetScope = (alarm, members) => recipient(alarm, members) || '';
const presetAlarmActive = (alarm, now) => !!alarm.enabled && (!!alarm.days || alarm.at > now && alarm.skip !== alarm.at);

function eligibleForPreset(scope) {
  return alarms.filter(alarm => presetScope(alarm, room.members) === scope).sort(byClockTime);
}
function presetReference(id) { return doc(collectionIn('alarmPresets'), id); }

function renderPresets(scope) {
  const section = node('section', 'alarm-presets stack');
  const heading = node('div', 'heading section-heading');
  heading.append(node('h2', '', 'Папки будильников'), iconButton('add', 'Новая папка будильников',
    () => editPreset(scope), 'section-add'));
  section.append(heading);
  const eligible = new Map(eligibleForPreset(scope).map(alarm => [alarm.id, alarm]));
  const now = Date.now();
  const visible = presets.filter(preset => preset.target === scope).sort((a, b) => a.name.localeCompare(b.name, 'ru'));
  for (const preset of visible) {
    const linked = preset.alarmIds.map(id => eligible.get(id)).filter(Boolean);
    const active = linked.filter(alarm => presetAlarmActive(alarm, now)).length;
    const card = node('article', 'card preset-card');
    const edit = button('', () => editPreset(scope, preset), 'preset-edit');
    edit.setAttribute('aria-label', 'Изменить папку «' + preset.name + '»');
    edit.append(node('strong', '', preset.name), node('span', 'secondary small', active + ' из ' + linked.length + ' включено'));
    const control = node('input', 'alarm-switch');
    control.type = 'checkbox';
    control.setAttribute('role', 'switch');
    control.setAttribute('aria-label', 'Папка «' + preset.name + '»');
    control.checked = linked.length > 0 && active === linked.length;
    control.disabled = !linked.length || applyingPresets.has(preset.id);
    control.addEventListener('change', () => applyPreset(preset, control.checked, control));
    card.append(icon('folder'), edit, control);
    section.append(card);
  }
  main.append(section);
}

async function applyPreset(preset, enabled, control) {
  if (applyingPresets.has(preset.id)) return;
  applyingPresets.add(preset.id);
  control.disabled = true;
  const space = roomDoc();
  const reference = doc(space, 'alarmPresets', preset.id);
  const actor = user.uid;
  try {
    const linked = await runTransaction(db, async transaction => {
      const current = (await transaction.get(reference)).data();
      if (!current) throw problem('Папка удалена.');
      const group = (await transaction.get(space)).data();
      const documents = await Promise.all(current.alarmIds.map(id =>
        transaction.get(doc(space, 'schedules', id))));
      const now = Date.now();
      let count = 0;
      for (const item of documents) {
        const alarm = item.data();
        if (!alarm || presetScope(alarm, group.members) !== current.target) continue;
        count++;
        if (enabled ? presetAlarmActive(alarm, now) : !alarm.enabled) continue;
        const changes = { enabled, skip: 0, version: crypto.randomUUID(),
          author: actor, target: current.target, updated: serverTimestamp() };
        if (enabled && !alarm.days && alarm.at <= now) changes.at = nextUsingSameTime(alarm.at, zoneOf(alarm), now);
        transaction.update(item.ref, changes);
      }
      return count;
    });
    if (!linked) toast('В папке больше нет доступных будильников.');
  } catch (error) {
    report(error, error.messageCode || 'Не удалось переключить папку. Проверьте сеть.');
  } finally {
    applyingPresets.delete(preset.id);
    render();
  }
}

function editPreset(scope, preset) {
  const eligible = eligibleForPreset(scope);
  const selected = new Set(preset?.alarmIds || []);
  showDialog(preset ? 'Папка будильников' : 'Новая папка будильников', form => {
    field(form, 'Название папки', 'name', preset?.name, { max: 40, required: true });
    form.append(node('p', 'secondary', 'Выберите будильники для папки. Они останутся в основном списке.'));
    const links = node('div', 'preset-links stack');
    for (const alarm of eligible) {
      links.append(checkbox(timeLabel.format(alarm.at) + ' · ' + alarm.title, selected.has(alarm.id), input => {
        if (input.checked) selected.add(alarm.id);
        else selected.delete(alarm.id);
      }));
      links.lastChild.lastChild.classList.remove('done');
    }
    if (!eligible.length) links.append(node('p', 'secondary', 'В этом разделе пока нет будильников.'));
    form.append(links);
    if (preset) form.append(button('Удалить папку', action(async () => {
      if (!await confirmDelete('Удалить папку? Будильники останутся в списке.')) return;
      await deleteDoc(presetReference(preset.id));
      dialog.close();
    }), 'danger'));
  }, { run: async form => {
    const name = formValue(form, 'name').trim();
    if (!name) throw problem('Введите название папки.');
    const alarmIds = eligible.filter(alarm => selected.has(alarm.id)).map(alarm => alarm.id);
    if (alarmIds.length > presetLimit) throw problem('До 50 будильников в папке.');
    const data = { name, target: scope, alarmIds, updated: serverTimestamp() };
    if (preset) await updateDoc(presetReference(preset.id), data);
    else await addDoc(collectionIn('alarmPresets'), data);
  } });
}

function byClockTime(a, b) {
  return timeLabel.format(a.at).localeCompare(timeLabel.format(b.at));
}

function renderAlarms() {
  header('Будильники', 'Добавить будильник', () => editAlarm());
  const tabs = node('div', 'alarm-tabs');
  const partners = room.members.filter(id => id !== user.uid);
  const otherLabel = chosenMember && partners.includes(chosenMember) ? memberName(chosenMember) :
    partners.length === 1 ? memberName(partners[0]) : 'Участники';
  for (const [key, label] of [['both', 'Общие'], ['mine', 'Мои'], ['others', otherLabel]]) {
    const item = button(label, () => {
      if (key !== 'others' || partners.length < 2) {
        alarmRecipient = key;
        chosenMember = key === 'others' ? partners[0] || '' : '';
        render();
        return;
      }
      showDialog('Участники', form => {
        for (const member of partners) form.append(button(memberName(member), () => {
          alarmRecipient = key;
          chosenMember = member;
          dialog.close();
          render();
        }, 'setting-option'));
      });
    }, key === alarmRecipient ? 'primary' : '');
    item.setAttribute('aria-pressed', String(key === alarmRecipient));
    tabs.append(item);
  }
  main.append(tabs);

  const scope = alarmRecipient === 'both' ? 'both' : alarmRecipient === 'mine' ? user.uid : chosenMember;
  if (scope && (scope === 'both' || room.members.includes(scope))) renderPresets(scope);
  if (window.Notification?.permission === 'default') {
    main.append(button('Разрешить уведомления в браузере', enableNotifications, 'permission full'));
  }
  const toolbar = node('div', 'alarm-filter');
  const filter = node('select');
  filter.setAttribute('aria-label', 'Показать будильники');
  filter.append(new Option('Все будильники', 'all'), new Option('Включённые', 'enabled'),
    new Option('Выключенные', 'disabled'));
  filter.value = alarmFilter;
  filter.addEventListener('change', () => { alarmFilter = filter.value; render(); });
  toolbar.append(filter);
  main.append(toolbar);
  const list = node('div', 'stack alarm-list');
  const selected = activities().filter(alarm => {
    const target = recipient(alarm, room.members) || (alarm.target === 'other' ? 'other' : '');
    const belongs = alarmRecipient === 'both' ? target === 'both' : alarmRecipient === 'mine' ? target === user.uid :
      !!target && target !== 'both' && target !== user.uid && (!chosenMember || target === chosenMember);
    return belongs && (alarmFilter === 'all' || !!alarm.enabled === (alarmFilter === 'enabled'));
  }).sort(byClockTime);
  if (selected.length) selected.forEach(alarm => list.append(alarmCard(alarm)));
  else list.append(placeholder('Здесь пока нет будильников'));
  main.append(list);
}

function clockDial(at) {
  const make = (tag, attributes) => {
    const element = document.createElementNS('http://www.w3.org/2000/svg', tag);
    for (const [key, value] of Object.entries(attributes)) element.setAttribute(key, value);
    return element;
  };
  const face = make('svg', { viewBox: '-25 -25 50 50', 'aria-hidden': 'true', class: 'clock-dial' });
  face.append(make('circle', { r: 23, fill: 'none', stroke: 'currentColor', opacity: .39 }));
  for (let index = 0; index < 60; index++) {
    face.append(make('line', { x1: 0, x2: 0, y1: -21.16, y2: index % 5 ? -19.78 : -17.48,
      stroke: 'currentColor', opacity: .39, transform: 'rotate(' + index * 6 + ')' }));
  }
  const date = new Date(at);
  const minutes = date.getMinutes();
  for (const [hand, rotation] of [[-11.27, date.getHours() * 30 + minutes * .5], [-16.56, minutes * 6]]) {
    face.append(make('line', { x1: 0, x2: 0, y1: 0, y2: hand, stroke: 'currentColor',
      'stroke-width': 2, transform: 'rotate(' + rotation + ')' }));
  }
  return face;
}

function alarmCard(alarm, hero = false, occurrence = nextAlarm(alarm)) {
  const card = node('article', 'card alarm-card' + (hero ? ' hero' : ''));
  const at = occurrence || alarm.at;
  const edit = button('', () => editAlarm(alarm), 'alarm-info');
  edit.setAttribute('aria-label', 'Изменить будильник «' + alarm.title + '»');
  if (hero) {
    const heading = node('span', 'alarm-hero-heading');
    heading.append(node('span', '', 'Ближайший будильник'));
    edit.append(heading);
  }
  const timeRow = node('span', 'alarm-time-row');
  timeRow.append(node('strong', 'alarm-time' + (hero ? ' clock' : '') + (alarm.enabled ? '' : ' off'), timeLabel.format(at)));
  const target = recipient(alarm, room.members);
  const people = target === 'both' ? room.members : target ? [target] : [];
  const zones = node('span', 'alarm-zones');
  for (const id of people) {
    const row = node('span', 'alarm-zone');
    row.append(node('span', '', id === user.uid ? 'Вы' : memberName(id)),
      node('strong', '', offsetLabel(at, id === user.uid ? deviceZone() : profiles.get(id)?.zone)));
    zones.append(row);
  }
  if (hero) timeRow.append(clockDial(at));
  else timeRow.append(zones);
  const days = weekdays.filter((_, index) => alarm.days & (1 << index));
  const minutes = Math.max(1, Math.ceil((at - Date.now()) / 60000));
  const hours = Math.floor(minutes / 60);
  const remaining = hours >= 24 ? Math.floor(hours / 24) + ' д' :
    hours ? hours + ' ч' + (minutes % 60 ? ' ' + minutes % 60 + ' мин' : '') : minutes + ' мин';
  let subtitle = days.length ? days.join(', ') : 'Однократно';
  if (alarm.days === 127) subtitle = 'Каждый день';
  if (alarm.days === 31) subtitle = 'Будни';
  if (occurrence) subtitle = 'Через ' + remaining;
  edit.append(timeRow, node('span', 'alarm-subtitle', subtitle + '  ·  ' + alarm.title));
  if (hero) edit.append(zones);
  card.append(edit);
  if (!hero) {
    const control = node('input', 'alarm-switch');
    control.type = 'checkbox';
    control.checked = !!alarm.enabled;
    control.setAttribute('role', 'switch');
    control.setAttribute('aria-label', 'Будильник «' + alarm.title + '»');
    control.addEventListener('change', () => {
      const enabled = control.checked;
      toggleAlarm(alarm, enabled).catch(error => {
        if (control.isConnected) control.checked = !enabled;
        report(error, 'Не удалось переключить будильник.');
      });
    });
    card.append(control);
  }
  return card;
}
async function writeAlarm(alarm, changes, full = false) {
  const fields = { ...changes, version: crypto.randomUUID(), updated: serverTimestamp(), author: user.uid };
  if (!alarm) {
    await addDoc(collectionIn('schedules'), fields);
    return;
  }
  if (alarm.id === 'legacy') {
    const reference = roomDoc();
    const target = doc(collectionIn('schedules'));
    await runTransaction(db, async transaction => {
      const current = await transaction.get(reference);
      if (current.data()?.alarmVersion !== alarm.version || current.data()?.alarmAt !== alarm.at) {
        throw problem('Другой участник уже изменил будильник.');
      }
      transaction.update(reference, { alarmAt: 0, alarmVersion: crypto.randomUUID() });
      transaction.set(target, { title: alarm.title, at: alarm.at, enabled: true, target: 'both',
        days: 0, skip: 0, zone: deviceZone(), ...fields });
    });
    return;
  }
  const reference = doc(collectionIn('schedules'), alarm.id);
  if (full) {
    await runTransaction(db, async transaction => {
      const current = await transaction.get(reference);
      if (current.data()?.version !== alarm.version) throw problem('Другой участник уже изменил будильник.');
      transaction.update(reference, fields);
    });
  } else {
    await updateDoc(reference, fields);
  }
}
async function toggleAlarm(alarm, enabled) {
  const fields = { enabled, skip: 0 };
  if (enabled && !alarm.days && alarm.at <= Date.now()) fields.at = nextUsingSameTime(alarm.at, zoneOf(alarm));
  if (alarm.target === 'other') fields.target = recipient(alarm, room.members) || 'other';
  await writeAlarm(alarm, fields);
}
function timeWheel(label, fieldName, current, maximum) {
  const wheel = node('div', 'time-wheel');
  const input = node('input');
  input.type = 'text';
  input.inputMode = 'numeric';
  input.pattern = '[0-9]{1,2}';
  input.name = fieldName;
  input.required = true;
  input.maxLength = 2;
  input.setAttribute('aria-label', label);
  const wrap = value => ((value % (maximum + 1)) + maximum + 1) % (maximum + 1);
  const pad = value => String(value).padStart(2, '0');
  const previous = button('', () => select(wrap(Number(input.value) - 1)), 'wheel-neighbor');
  const next = button('', () => select(wrap(Number(input.value) + 1)), 'wheel-neighbor');
  previous.setAttribute('aria-label', 'Уменьшить: ' + label);
  next.setAttribute('aria-label', 'Увеличить: ' + label);
  function preview() {
    const value = Number(input.value);
    previous.textContent = pad(wrap(value - 1));
    next.textContent = pad(wrap(value + 1));
    previous.disabled = next.disabled = !Number.isInteger(value);
    input.setCustomValidity(value > maximum ? 'Значение должно быть от 00 до ' + maximum : '');
  }
  function select(value) {
    input.value = pad(value);
    preview();
  }
  input.addEventListener('input', preview);
  input.addEventListener('keydown', event => {
    if (event.key === 'ArrowUp' || event.key === 'ArrowDown') {
      event.preventDefault();
      select(wrap(Number(input.value) + (event.key === 'ArrowUp' ? 1 : -1)));
    }
  });
  select(Number(current));
  wheel.append(previous, input, next);
  return wheel;
}

function editAlarm(alarm) {
  const zone = alarm ? zoneOf(alarm) : deviceZone();
  const now = Date.now();
  const initialTime = localDateTime(alarm ? nextAlarm(alarm) || alarm.at : now + 5 * 60000, zone);
  const [initialDate, initialClock] = initialTime.split('T');
  const [hour, minute] = initialClock.split(':');
  const currentTarget = alarm ? recipient(alarm, room.members) || 'other' :
    view === 'alarms' && alarmRecipient === 'mine' ? user.uid :
    view === 'alarms' && alarmRecipient === 'others' ? chosenMember || 'other' : 'both';
  let dated = !alarm?.days;
  let selectedDays = alarm?.days || 0;
  showDialog(alarm ? 'Будильник' : 'Новый будильник', form => {
    const wheels = node('div', 'time-wheels');
    wheels.append(timeWheel('Часы', 'hour', hour, 23), node('span', 'wheel-colon', ':'),
      timeWheel('Минуты', 'minute', minute, 59));
    form.append(wheels);
    const title = field(form, 'Надпись будильника', 'title', alarm?.title || 'Подъём', { max: 80, required: true });
    title.className = 'alarm-editor-title';

    const modes = node('div', 'alarm-editor-modes');
    const days = node('div', 'alarm-editor-days');
    const dateField = node('div', 'alarm-editor-date');
    const date = field(dateField, 'Дата · ' + zone, 'date', initialDate, { type: 'date', required: true });
    const repeat = button('Повтор по дням', () => showMode(false));
    const onDate = button('Выбрать дату', () => showMode(true));
    modes.append(repeat, onDate);
    weekdays.forEach((day, index) => {
      const bit = 1 << index;
      const control = button(day, () => {
        selectedDays ^= bit;
        control.setAttribute('aria-pressed', String(!!(selectedDays & bit)));
      }, 'weekday');
      control.setAttribute('aria-pressed', String(!!(selectedDays & bit)));
      days.append(control);
    });
    function showMode(isDate) {
      dated = isDate;
      repeat.classList.toggle('primary', !isDate);
      repeat.setAttribute('aria-pressed', String(!isDate));
      onDate.classList.toggle('primary', isDate);
      onDate.setAttribute('aria-pressed', String(isDate));
      days.hidden = isDate;
      dateField.hidden = !isDate;
      date.disabled = !isDate;
    }
    showMode(dated);
    form.append(modes, days, dateField);
    choice(form, 'Кому звонить', 'target', [['both', 'Всем'], [user.uid, 'Мне'],
      ...room.members.filter(id => id !== user.uid).map(id => [id, memberName(id)]),
      ...(currentTarget === 'other' || room.members.length === 1 ? [['other', 'Будущему участнику']] : [])], currentTarget);
    if (alarm) form.append(button('Удалить будильник', action(async () => {
      if (!await confirmDelete('Удалить будильник для всей группы?')) return;
      if (alarm.id === 'legacy') {
        const reference = roomDoc();
        await runTransaction(db, async transaction => {
          const current = await transaction.get(reference);
          if (current.data()?.alarmVersion !== alarm.version) throw problem('Другой участник уже изменил будильник.');
          transaction.update(reference, { alarmAt: 0, alarmVersion: crypto.randomUUID() });
        });
      } else await deleteDoc(doc(collectionIn('schedules'), alarm.id));
      dialog.close();
    }), 'danger'));
  }, { layout: 'alarm-editor', run: async form => {
    const title = formValue(form, 'title').trim();
    if (!title) throw problem('Введите надпись.');
    const clock = ['hour', 'minute'].map(name => formValue(form, name).padStart(2, '0')).join(':');
    const requested = (dated ? formValue(form, 'date') : initialDate) + 'T' + clock;
    const days = dated ? 0 : selectedDays;
    if (!dated && !days) throw problem('Выберите дни повтора.');
    const unchanged = alarm && requested === initialTime && days === (alarm.days || 0);
    const at = unchanged ? alarm.at : wallTime(requested, zone);
    if (!at || !days && at <= Date.now() && (!alarm || !unchanged)) throw problem('Укажите будущее время.');
    const target = formValue(form, 'target');
    await writeAlarm(alarm, { title, at, days, zone, enabled: alarm?.enabled ?? true,
      skip: unchanged ? alarm.skip || 0 : 0, target }, true);
    if (view === 'alarms') {
      alarmRecipient = target === 'both' ? 'both' : target === user.uid ? 'mine' : 'others';
      chosenMember = alarmRecipient === 'others' && target !== 'other' ? target : '';
      render();
    }
  } });
}

if ('serviceWorker' in navigator) {
  notificationWorker = navigator.serviceWorker.register('./sw.js').catch(() => null);
}
async function enableNotifications() {
  if (!('Notification' in window) || !notificationWorker) {
    toast('Разрешите уведомления в поддерживаемом браузере. На iPhone сначала добавьте сайт на экран «Домой».');
    return;
  }
  try {
    const permission = await Notification.requestPermission();
    if (permission === 'granted') {
      await notificationWorker;
      toast('Уведомления включены. Держите сайт открытым, чтобы получать сигналы.');
    } else toast('Уведомления не разрешены. Проверьте настройки сайта.');
  } catch { toast('Браузер не смог включить уведомления.'); }
}
async function checkNotifications() {
  const now = Date.now();
  const since = Math.max(lastNotificationCheck, now - 120000);
  lastNotificationCheck = now;
  if (!room || !user || !notificationWorker || window.Notification?.permission !== 'granted') return;
  const roomAtCheck = roomId;
  const tasks = activities().filter(scheduleForMe);
  for (const note of notes) {
    if (!(note.dueAt > 0) || note.done || note.archived) continue;
    const allowed = note.reminder === 'both' || note.reminder === 'self' && note.reminderOwner === user.uid ||
      note.reminder === 'other' && room.members.find(member => member !== note.reminderOwner) === user.uid;
    if (allowed) tasks.push({ id: 'note-' + note.id, title: note.text, at: note.dueAt, enabled: true, note: true });
  }
  for (const task of tasks) {
    const when = nextAlarm(task, since);
    if (!(when > 0 && when <= now) || fired.get(task.id) === when) continue;
    fired.set(task.id, when);
    const tag = 'ryadom-' + roomAtCheck + '-' + task.id + '-' + when;
    const worker = await notificationWorker;
    if (roomAtCheck !== roomId || !user || !worker) return;
    try { await worker.showNotification(task.note ? 'Напоминание' : 'Будильник', {
      body: task.title, icon: './icon-192.png', tag
    }); } catch { toast(task.title); }
  }
}
setInterval(checkNotifications, 5000);
document.addEventListener('visibilitychange', () => {
  if (document.visibilityState === 'visible') {
    checkNotifications();
    if (room && view === 'today') render();
  }
});
