/** @OnlyCurrentDoc */

const KKBOT_ENDPOINT = 'https://133.167.65.231/product/kkbot/v1/api';
const KKBOT_FORM_RANGES = {out: 'D2:D7', in: 'D9:D14', move: 'D16:D20'};
const KKBOT_ASSET_KINDS = ['現金', '預金'];
const KKBOT_ACCOUNT_KINDS = [...KKBOT_ASSET_KINDS, 'カード未払金', '借入金'];

function onOpen() {
  SpreadsheetApp.getUi().createMenu('家計ぼっと')
    .addItem('支出を登録', 'kkbotOut')
    .addItem('収入を登録', 'kkbotIn')
    .addItem('振替を登録', 'kkbotMove')
    .addItem('取引を修正', 'kkbotFix')
    .addSeparator()
    .addItem('接続情報', 'kkbotConnection')
    .addToUi();
}

function kkbotOut() {
  kkbotRegister_('out');
}

function kkbotIn() {
  kkbotRegister_('in');
}

function kkbotMove() {
  kkbotRegister_('move');
}

function kkbotFix() {
  const book = SpreadsheetApp.getActiveSpreadsheet();
  const ui = SpreadsheetApp.getUi();
  const range = book.getSheetByName('入力画面').getRange('D22:D28');
  const values = range.getValues().flat();
  const form = JSON.stringify(values);
  const properties = PropertiesService.getUserProperties();
  const key = 'kkbot.pending.fix';
  try {
    const token = ScriptApp.getIdentityToken();
    if (!token) {
      throw new Error('Apps Script の Google アカウント認証を確認してください。');
    }
    const pending = JSON.parse(properties.getProperty(key) || 'null');
    let payload;
    if (pending) {
      if (pending.form !== form) {
        throw new Error('前の修正結果を確認できていません。元の入力に戻して再試行してください。');
      }
      payload = pending.payload;
    } else {
      const transactionId = String(values[0]).trim().toUpperCase();
      const action = {'訂正': 'correct', '取消': 'cancel'}[String(values[1]).trim()];
      if (!transactionId || !action) {
        throw new Error('取引IDと操作（訂正・取消）を指定してください。');
      }
      const request = {spreadsheetId: book.getId(), transactionId};
      const preview = kkbotRequest_(token, {...request, action: 'inspect'});
      if (preview.status !== 200) {
        throw new Error(preview.result.message || '仕訳の対象を確認できませんでした。');
      }
      const target = preview.result;
      payload = {...request, action, snapshot: target.snapshot, operationId: Utilities.getUuid()};
      const master = book.getSheetByName('科目マスタ');
      const count = Math.max(0, master.getLastRow() - 1);
      const masterRows = count ? master.getRange(2, 1, count, 5).getValues() : [];
      const enabled = masterRows.filter(row => row[4] === true);
      const names = new Map(masterRows.map(row => [row[0], row[1]]));
      const current = kkbotFixDetail_(target, names);
      let proposed = 'この仕訳を取り消します。';
      if (action === 'cancel') {
        if (values.slice(2).some(value => String(value).trim() !== '')) {
          throw new Error('取消では訂正後の入力欄を空にしてください。');
        }
      } else {
        const change = kkbotFixFields_(target.type, values.slice(2), enabled);
        Object.assign(payload, change);
        const fields = {...target, ...change};
        const sides = {out: [fields.category, fields.from], in: [fields.to, fields.category],
          move: [fields.to, fields.from]}[target.type];
        proposed = '訂正後\n' + kkbotFixDetail_({...fields, debit: sides[0], credit: sides[1]}, names);
      }
      if (ui.alert('取引 ' + transactionId, '現在の仕訳\n' + current + '\n\n' + proposed,
          ui.ButtonSet.OK_CANCEL) !== ui.Button.OK) {
        return;
      }
    }
    const lock = LockService.getDocumentLock();
    if (!lock.tryLock(3000)) {
      throw new Error('ほかの登録を処理しています。時間をおいて再試行してください。');
    }
    try {
      if (JSON.stringify(range.getValues().flat()) !== form) {
        throw new Error('入力欄が変更されました。もう一度対象を確認してください。');
      }
      const saved = JSON.parse(properties.getProperty(key) || 'null');
      if (saved && saved.payload.operationId !== payload.operationId) {
        throw new Error('別の修正が処理されています。結果を確認してから再試行してください。');
      }
      properties.setProperty(key, JSON.stringify({form, payload}));
      const response = kkbotRequest_(token, payload);
      if (response.status !== 200 || !response.result.transactionId) {
        if ([400, 401, 403, 404, 409, 413, 415].includes(response.status)) {
          properties.deleteProperty(key);
        }
        throw new Error(response.result.message || '修正結果を確認できませんでした。同じ入力で再試行してください。');
      }
      if (JSON.stringify(range.getValues().flat()) === form) {
        range.clearContent();
        SpreadsheetApp.flush();
      }
      properties.deleteProperty(key);
      book.toast((payload.action === 'cancel' ? '取り消しました ' : '訂正しました ')
          + response.result.transactionId, '家計ぼっと', 10);
    } finally {
      lock.releaseLock();
    }
  } catch (failure) {
    book.toast(failure.message, '家計ぼっと', 10);
  }
}

function kkbotFixFields_(type, values, accounts) {
  const change = {};
  if (String(values[0]).trim() !== '') {
    const amount = Number(values[0]);
    if (!Number.isSafeInteger(amount) || amount < 1 || amount > 999999999999999) {
      throw new Error('訂正後金額を1円以上15桁以内の整数で入力してください。');
    }
    change.amount = amount;
  }
  const kinds = {category: {out: ['費目'], in: ['収入科目']},
    from: {out: KKBOT_ACCOUNT_KINDS, move: KKBOT_ACCOUNT_KINDS},
    to: {in: KKBOT_ASSET_KINDS, move: KKBOT_ACCOUNT_KINDS}};
  const fields = ['category', 'from', 'to'];
  fields.forEach((field, index) => {
    const value = String(values[index + 1]).trim();
    if (value) {
      if (!kinds[field][type]) {
        throw new Error('元の取引種別で使用する科目・口座だけを指定してください。');
      }
      change[field] = kkbotAccount_(accounts, value, kinds[field][type]);
    }
  });
  const memo = String(values[4]).trim();
  if (memo) {
    change.memo = memo === '（削除）' ? '' : memo;
  }
  if (Object.keys(change).length === 0) {
    throw new Error('訂正する項目を入力してください。');
  }
  return change;
}

function kkbotFixDetail_(entry, names) {
  return entry.date + ' / ' + Number(entry.amount).toLocaleString('ja-JP') + ' 円\n借方 '
    + (names.get(entry.debit) || entry.debit) + ' / 貸方 ' + (names.get(entry.credit) || entry.credit)
    + (entry.memo ? '\nメモ ' + entry.memo : '');
}

function kkbotRequest_(token, payload) {
  try {
    const response = UrlFetchApp.fetch(KKBOT_ENDPOINT, {
      method: 'post',
      contentType: 'application/json',
      headers: {Authorization: 'Bearer ' + token},
      payload: JSON.stringify(payload),
      followRedirects: false,
      muteHttpExceptions: true
    });
    return {status: response.getResponseCode(), result: JSON.parse(response.getContentText())};
  } catch (failure) {
    throw new Error('通信結果を確認できませんでした。入力を変えずに再試行してください。');
  }
}

function kkbotConnection() {
  const token = ScriptApp.getIdentityToken();
  if (!token) {
    SpreadsheetApp.getUi().alert('Apps Script の Google アカウント認証を確認してください。');
    return;
  }
  const bytes = Utilities.base64DecodeWebSafe(token.split('.')[1]);
  const claims = JSON.parse(Utilities.newBlob(bytes).getDataAsString());
  SpreadsheetApp.getUi().alert('aud: ' + claims.aud + '\nsub: ' + claims.sub);
}

function kkbotRegister_(type) {
  const book = SpreadsheetApp.getActiveSpreadsheet();
  const lock = LockService.getDocumentLock();
  if (!lock.tryLock(3000)) {
    book.toast('ほかの登録を処理しています。時間をおいて再試行してください。', '家計ぼっと');
    return;
  }
  let resultMessage;
  try {
    resultMessage = kkbotSubmit_(book, type);
  } catch (failure) {
    resultMessage = failure.message;
  } finally {
    lock.releaseLock();
  }
  book.toast(resultMessage, '家計ぼっと', 10);
}

function kkbotSubmit_(book, type) {
  const range = book.getSheetByName('入力画面').getRange(KKBOT_FORM_RANGES[type]);
  const values = range.getValues().flat();
  const payload = kkbotPayload_(book, type, values);
  const snapshot = JSON.stringify(payload);
  const token = ScriptApp.getIdentityToken();
  if (!token) {
    return 'Apps Script の Google アカウント認証を確認してください。';
  }

  const properties = PropertiesService.getUserProperties();
  const key = 'kkbot.pending.' + type;
  const prior = JSON.parse(properties.getProperty(key) || 'null');
  if (prior && !prior.completed && prior.snapshot !== snapshot) {
    return '前の登録結果を確認できていません。元の入力に戻して再試行してください。';
  }
  const operationId = prior && prior.snapshot === snapshot ? prior.operationId : Utilities.getUuid();
  properties.setProperty(key, JSON.stringify({snapshot, operationId, completed: false}));

  const {status, result} = kkbotRequest_(token, {...payload, operationId});
  if (status !== 200 || !result?.transactionId) {
    if ([400, 413, 415].includes(status)
        || ((!prior || prior.completed) && [401, 403, 409].includes(status))) {
      properties.deleteProperty(key);
    }
    return result?.message || '登録結果を確認できませんでした。入力を変えずに再試行してください。';
  }

  properties.setProperty(key, JSON.stringify({snapshot, operationId, completed: true}));
  if (JSON.stringify(range.getValues().flat()) === JSON.stringify(values)) {
    range.clearContent();
    SpreadsheetApp.flush();
    properties.deleteProperty(key);
  }
  return '登録しました ' + result.transactionId;
}

function kkbotPayload_(book, type, values) {
  const amount = Number(values[1]);
  if (!Number.isSafeInteger(amount) || amount < 1 || amount > 999999999999999) {
    throw new Error('金額を1円以上15桁以内の整数で入力してください。');
  }
  const date = values[0] instanceof Date
    ? Utilities.formatDate(values[0], book.getSpreadsheetTimeZone(), 'yyyy-MM-dd')
    : String(values[0]).trim();
  const payload = {spreadsheetId: book.getId(), type, amount, date};
  const master = book.getSheetByName('科目マスタ');
  const accounts = master.getRange(2, 1, master.getLastRow() - 1, 5).getValues()
    .filter(row => row[4] === true);
  if (type === 'move') {
    payload.from = kkbotAccount_(accounts, values[2], KKBOT_ACCOUNT_KINDS);
    payload.to = kkbotAccount_(accounts, values[3], KKBOT_ACCOUNT_KINDS);
    payload.memo = String(values[4]).trim();
  } else {
    payload.category = kkbotAccount_(accounts, values[2], [type === 'out' ? '費目' : '収入科目']);
    const accountField = type === 'out' ? 'from' : 'to';
    const kinds = type === 'out' ? KKBOT_ACCOUNT_KINDS : KKBOT_ASSET_KINDS;
    payload[accountField] = kkbotAccount_(accounts, values[3], kinds);
    payload.counterparty = String(values[4]).trim();
    payload.memo = String(values[5]).trim();
  }
  return payload;
}

function kkbotAccount_(accounts, value, kinds) {
  const text = String(value).trim();
  const allowed = accounts.filter(row => kinds.includes(row[3]));
  const byId = allowed.find(row => row[0] === text);
  if (byId) {
    return byId[0];
  }
  const byName = allowed.filter(row => row[1] === text);
  if (byName.length !== 1) {
    throw new Error('科目マスタの有効な科目を指定してください。同名の場合は科目IDを入力してください。');
  }
  return byName[0][0];
}
