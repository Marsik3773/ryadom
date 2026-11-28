import { initializeApp } from 'firebase/app';
import { browserLocalPersistence, connectAuthEmulator, getAuth, GoogleAuthProvider, onAuthStateChanged,
  setPersistence, signInWithPopup, signOut } from 'firebase/auth';
import { addDoc, arrayUnion, collection, connectFirestoreEmulator, deleteDoc, deleteField, doc, FieldPath, getDoc,
  initializeFirestore, onSnapshot, persistentLocalCache, persistentMultipleTabManager, query, runTransaction,
  serverTimestamp, setDoc, updateDoc, where } from 'firebase/firestore';
import { deviceZone, localDateTime, nextAlarm, nextUsingSameTime, offsetLabel, recipient, weekdays, wallTime, zoneOf } from './schedule.js';

const $ = id => document.getElementById(id);
const main = $('main');
const dialog = $('dialog');
const codePattern = /^[\w-]{32}$/;
const views = { today: 'Сегодня', notes: 'Заметки', alarms: 'Будильники' };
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
let groups = [], profiles = new Map(), folders = [], notes = [], alarms = [], roomSubscriptions = [];
let view = 'today', search = '', folder = '', archived = false, alarmFilter = 'all';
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
function toast(message) {
  const element = $('toast');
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
  folder = '';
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
    ['schedules', snapshot => alarms = dataRows(snapshot)]
  ]) {
    roomSubscriptions.push(onSnapshot(collectionIn(name), snapshot => {
      if (id !== roomId) return;
      update(snapshot);
      render();
    }, error => { if (id === roomId) report(error); }));
  }
}
function updateGroups() {
  const select = $('groups');
  const known = [...groups];
  if (roomId && !known.includes(roomId)) known.unshift(roomId);
  select.replaceChildren();
  if (!known.length) select.append(new Option('Нет пространства', ''));
  for (const [index, id] of known.entries()) select.append(new Option('Группа ' + (index + 1), id));
  select.append(new Option('Создать или войти по коду', 'add'));
  if (roomId) select.value = roomId;
  $('manage').disabled = !room;
}
$('groups').addEventListener('change', event => {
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
  $('gate').hidden = !!user;
  $('layout').hidden = !user;
  $('account').hidden = !user;
  if (!user) return;
  $('account').textContent = user.displayName?.split(' ')[0] || 'Аккаунт';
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

function showDialog(title, draw, save) {
  dialog.replaceChildren();
  const heading = node('h2', '', title);
  heading.id = 'dialog-title';
  const form = node('form', 'fields');
  form.append(heading);
  draw(form);
  const controls = node('div', 'actions');
  controls.append(button(save ? 'Отмена' : 'Готово', () => dialog.close(), 'quiet'));
  if (save) {
    const submit = node('button', 'button primary', save.label || 'Сохранить');
    submit.type = 'submit';
    controls.append(submit);
    form.addEventListener('submit', async event => {
      event.preventDefault();
      if (submit.disabled) return;
      submit.disabled = true;
      try { await save.run(form, event.submitter); dialog.close(); }
      catch (error) { report(error, error.messageCode || save.error); }
      finally { submit.disabled = false; }
    });
  }
  form.append(controls);
  dialog.append(form);
  if (!dialog.open) dialog.showModal();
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
$('manage').addEventListener('click', () => {
  if (!room) return;
  showDialog('Участники', form => {
    const participants = node('ul');
    room.members.forEach(uid => {
      const item = node('li', 'member');
      const photo = profiles.get(uid)?.photo;
      if (/^[A-Za-z0-9+/=]+$/.test(photo || '')) {
        const avatar = node('img', 'avatar');
        avatar.src = 'data:image/jpeg;base64,' + photo;
        avatar.alt = '';
        item.append(avatar);
      }
      item.append(node('span', '', memberName(uid)));
      participants.append(item);
    });
    form.append(participants);
    const code = field(form, 'Код приглашения', 'code', roomId);
    code.readOnly = true;
    form.append(button('Скопировать приглашение', action(async () => navigator.clipboard.writeText(roomId), 'Код скопирован.')));
    form.append(button('Открыть другую группу', groupDialog, 'quiet'));
  });
});
$('account').addEventListener('click', () => showDialog('Аккаунт', form => {
  form.append(node('p', '', user.email || user.displayName || 'Google'));
  if (room) form.append(button('Изменить имя в группе', () => showDialog('Имя в группе', inner => {
    field(inner, 'Имя', 'name', profiles.get(user.uid)?.name || user.displayName, { max: 40, required: true });
  }, { run: async inner => {
    const name = formValue(inner, 'name').trim();
    if (!name) throw problem('Введите имя.');
    await setDoc(doc(collectionIn('profiles'), user.uid), { name, avatar: profiles.get(user.uid)?.avatar || '●' }, { merge: true });
  } })));
  form.append(button('Уведомления в браузере', enableNotifications, 'quiet'));
  form.append(button('Выйти', action(async () => { await signOut(auth); dialog.close(); }), 'quiet'));
}));

function header(title, actionButton) {
  const row = node('div', 'heading');
  row.append(node('h1', '', title));
  if (actionButton) row.append(actionButton);
  main.append(row);
}
function placeholder(text) {
  const panel = node('div', 'card secondary', text);
  return panel;
}
function render() {
  if (!user) return;
  $('account').textContent = profiles.get(user.uid)?.name || user.displayName?.split(' ')[0] || 'Аккаунт';
  $('manage').disabled = !room;
  $('tabs').replaceChildren(...Object.entries(views).map(([id, label]) => {
    const tab = button(label, () => {
      view = id;
      render();
      main.focus();
    });
    tab.className = 'nav-button';
    if (id === view) tab.setAttribute('aria-current', 'page');
    return tab;
  }));
  const focusedSearch = document.activeElement?.id === 'search';
  const selection = focusedSearch ? document.activeElement.selectionStart : 0;
  main.replaceChildren();
  if (!room) {
    header(roomId ? 'Открываем группу' : 'Ваше пространство');
    if (roomId) return;
    const panel = node('div', 'card');
    panel.append(node('p', '', 'Откройте существующую группу по коду приглашения или создайте новую.'),
      button('Открыть группы', groupDialog, 'primary'));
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
}
function renderToday() {
  main.append(node('p', 'secondary', fullDate.format(Date.now())));
  header('Сегодня', button('Новая заметка', () => editNote(), 'primary'));
  const now = Date.now();
  let nearest;
  for (const alarm of activities()) {
    if (!scheduleForMe(alarm)) continue;
    const at = nextAlarm(alarm, now);
    if (at && (!nearest || at < nearest.at)) nearest = { alarm, at };
  }
  const hero = node('section', 'card hero');
  hero.append(node('h2', '', 'Ближайший будильник'));
  if (nearest) {
    hero.append(node('p', 'clock', timeLabel.format(nearest.at)),
      node('p', '', nearest.alarm.title + ' · ' + dateLabel.format(nearest.at)));
  } else {
    hero.append(node('p', 'secondary', 'На ближайшее время ничего не запланировано.'),
      button('Поставить будильник', () => editAlarm()));
  }
  main.append(hero);
  const section = node('section', 'section stack');
  section.append(node('h2', '', 'Заметки'));
  const relevant = notes.filter(note => !note.archived).sort((a, b) => Number(!!b.pinned) - Number(!!a.pinned)).slice(0, 3);
  if (relevant.length) relevant.forEach(note => section.append(noteCard(note)));
  else section.append(placeholder('В группе ещё нет заметок.'));
  main.append(section);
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
function noteCard(note) {
  const card = node('article', 'card');
  card.append(checkbox(note.text, note.done, input => {
    patchNote(note, { done: input.checked }).catch(error => report(error));
  }));
  card.firstChild.lastChild.classList.add('note-text');
  if (/^[A-Za-z0-9+/=]+$/.test(note.image || '')) {
    const image = node('img', 'note-photo');
    image.loading = 'lazy';
    image.src = 'data:image/jpeg;base64,' + note.image;
    image.alt = 'Фото заметки';
    card.append(image);
  }
  const details = [note.pinned ? 'Закреплено' : '', note.tag, folders.find(item => item.id === note.folder)?.name,
    note.dueAt ? dateLabel.format(note.dueAt) + ' · ' + timeLabel.format(note.dueAt) : '',
    note.assignee && room.members.includes(note.assignee) ? memberName(note.assignee) : ''].filter(Boolean);
  if (details.length) card.append(node('p', 'secondary small', details.join(' · ')));
  for (const [id, item] of checklist(note)) {
    card.append(checkbox(item.text, item.done, input => {
      updateDoc(noteReference(note), new FieldPath('items', id, 'done'), input.checked,
        new FieldPath('updated'), serverTimestamp()).catch(error => report(error));
    }));
  }
  const controls = node('div', 'actions');
  controls.append(button('Изменить', () => editNote(note), 'quiet'),
    button(note.archived ? 'Вернуть' : 'В архив', action(() => patchNote(note, { archived: !note.archived })), 'quiet'));
  card.append(controls);
  return card;
}
function renderNotes() {
  header('Заметки', button('Новая заметка', () => editNote(), 'primary'));
  const controls = node('div', 'row filters');
  const searchField = node('input');
  searchField.id = 'search';
  searchField.type = 'search';
  searchField.placeholder = 'Поиск по заметкам';
  searchField.setAttribute('aria-label', 'Поиск по заметкам');
  searchField.value = search;
  const folderField = node('select');
  folderField.setAttribute('aria-label', 'Папка');
  folderField.append(new Option('Все папки', ''), ...folders.map(item => new Option(item.name, item.id)));
  folderField.value = folder;
  controls.append(searchField, folderField,
    button(archived ? 'К активным' : 'Архив', () => { archived = !archived; render(); }, 'quiet'),
    button('Папки', manageFolders, 'quiet'));
  const results = node('div', 'section stack');
  main.append(controls, results);
  function update() {
    results.replaceChildren();
    const term = search.trim().toLocaleLowerCase('ru');
    const filtered = notes.filter(note => !!note.archived === archived && (!folder || note.folder === folder) &&
      (!term || [note.text, note.tag, ...checklist(note).map(([, item]) => item.text)].some(value =>
        (value || '').toLocaleLowerCase('ru').includes(term))))
      .sort((a, b) => Number(!!b.pinned) - Number(!!a.pinned));
    if (filtered.length) filtered.forEach(note => results.append(noteCard(note)));
    else results.append(placeholder(term ? 'Ничего не найдено.' : 'Здесь ещё нет заметок.'));
  }
  searchField.addEventListener('input', () => { search = searchField.value; update(); });
  folderField.addEventListener('change', () => { folder = folderField.value; update(); });
  update();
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
    field(form, 'Текст', 'text', note?.text, { multiline: true, max: 4000, required: true });
    field(form, 'Метка', 'tag', note?.tag, { max: 40 });
    field(form, 'Чек-лист · по одному пункту на строку', 'items', oldItems.map(([, item]) => item.text).join('\n'), { multiline: true });
    choice(form, 'Папка', 'folder', [['', 'Без папки'], ...folders.map(item => [item.id, item.name])], note?.folder || folder);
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
      if (!confirm('Удалить заметку для всей группы?')) return;
      await deleteDoc(noteReference(note));
      dialog.close();
    }), 'danger'));
  }, { run: async form => {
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

function renderAlarms() {
  header('Будильники', button('Новый будильник', () => editAlarm(), 'primary'));
  const toolbar = node('div', 'row filters');
  const filter = node('select');
  filter.setAttribute('aria-label', 'Показать будильники');
  filter.append(new Option('Все будильники', 'all'), new Option('Мои и общие', 'mine'),
    new Option('Включённые', 'enabled'), new Option('Выключенные', 'disabled'));
  filter.value = alarmFilter;
  filter.addEventListener('change', () => { alarmFilter = filter.value; render(); });
  toolbar.append(filter, button('Уведомления на этом устройстве', enableNotifications, 'quiet'));
  main.append(toolbar);
  const list = node('div', 'section stack');
  const selected = activities().filter(alarm => alarmFilter === 'all' ||
    alarmFilter === 'mine' && scheduleForMe(alarm) ||
    alarmFilter === 'enabled' && alarm.enabled ||
    alarmFilter === 'disabled' && !alarm.enabled).sort((a, b) => a.at - b.at);
  if (selected.length) selected.forEach(alarm => list.append(alarmCard(alarm)));
  else list.append(placeholder('В этом списке пока нет будильников.'));
  main.append(list);
}
function alarmCard(alarm) {
  const card = node('article', 'card');
  const at = nextAlarm(alarm) || alarm.at;
  const row = node('div', 'row between');
  row.append(node('strong', 'alarm-time' + (alarm.enabled ? '' : ' off'), timeLabel.format(at)),
    checkbox('Включён', alarm.enabled, input => {
      const enabled = input.checked;
      toggleAlarm(alarm, enabled).catch(error => {
        if (input.isConnected) input.checked = !enabled;
        report(error, 'Не удалось переключить будильник.');
      });
    }));
  card.append(row, node('h3', '', alarm.title));
  const days = weekdays.filter((_, index) => alarm.days & (1 << index));
  const target = recipient(alarm, room.members);
  card.append(node('p', 'secondary small', (days.length ? days.join(', ') : dateLabel.format(at))
    + ' · ' + (target === 'both' ? 'Всей группе' : target ? memberName(target) : 'Будущему участнику')));
  const people = target === 'both' ? room.members : target ? [target] : [];
  const zones = people.map(id => memberName(id) + ' ' + offsetLabel(at, id === user.uid ? deviceZone() : profiles.get(id)?.zone));
  if (zones.length) card.append(node('p', 'secondary small', zones.join(' · ')));
  card.append(button('Изменить', () => editAlarm(alarm), 'quiet'));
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
function editAlarm(alarm) {
  const zone = alarm ? zoneOf(alarm) : deviceZone();
  const initialTime = alarm ? localDateTime(alarm.at, zone) : localDateTime(Date.now() + 5 * 60000, zone);
  const currentTarget = alarm ? recipient(alarm, room.members) || 'other' : 'both';
  showDialog(alarm ? 'Будильник' : 'Новый будильник', form => {
    field(form, 'Название', 'title', alarm?.title || 'Общий будильник', { max: 80, required: true });
    field(form, 'Дата и время · ' + zone, 'at', initialTime, { type: 'datetime-local', required: true });
    choice(form, 'Кому звонить', 'target', [['both', 'Всей группе'], ...room.members.map(id => [id, memberName(id)]),
      ...(currentTarget === 'other' ? [['other', 'Будущему участнику']] : [])], currentTarget);
    const fieldset = node('fieldset');
    fieldset.append(node('legend', '', 'Дни повтора'));
    const days = node('div', 'days');
    weekdays.forEach((day, index) => {
      const control = checkbox(day, alarm?.days & (1 << index), () => {});
      control.firstChild.name = 'day' + index;
      days.append(control);
    });
    fieldset.append(days);
    form.append(fieldset);
    if (alarm) form.append(button('Удалить будильник', action(async () => {
      if (!confirm('Удалить будильник для всей группы?')) return;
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
  }, { run: async form => {
    const title = formValue(form, 'title').trim();
    if (!title) throw problem('Введите название.');
    const requested = formValue(form, 'at');
    const at = alarm && requested === initialTime ? alarm.at : wallTime(requested, zone);
    const days = weekdays.reduce((mask, _, index) => mask | (form.elements['day' + index].checked ? 1 << index : 0), 0);
    if (!at || !days && at <= Date.now() && requested !== initialTime) throw problem('Укажите будущее время.');
    if (!alarm && !days && at <= Date.now()) throw problem('Укажите будущее время.');
    await writeAlarm(alarm, { title, at, days, zone, enabled: alarm?.enabled ?? true,
      skip: alarm?.at === at && alarm?.days === days ? alarm.skip || 0 : 0, target: formValue(form, 'target') }, true);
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
