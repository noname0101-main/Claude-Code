'use strict';

// Tester firestore.rules i Firestore-emulatoren: npm test

const { test, before, after, beforeEach } = require('node:test');
const fs = require('node:fs');
const path = require('node:path');
const { initializeTestEnvironment, assertSucceeds, assertFails } = require('@firebase/rules-unit-testing');
const { doc, getDoc, setDoc, updateDoc, deleteDoc, addDoc, collection, query, where, getDocs, Bytes } = require('firebase/firestore');

let env;
const FAR = 'far-uid';
const MOR = 'mor-uid';
const FREMMED = 'fremmed-uid';
const ENHED = 'emmas-telefon';
const NU = Date.now();

const google = (uid, email) => ({ firebase: { sign_in_provider: 'google.com' }, email, email_verified: true });
const db = (uid, token) => env.authenticatedContext(uid, token).firestore();
const far = () => db(FAR, google(FAR, 'far@gmail.com'));
const mor = () => db(MOR, google(MOR, 'mor@gmail.com'));
const fremmed = () => db(FREMMED, google(FREMMED, 'fremmed@gmail.com'));
const telefon = (uid = ENHED) => db(uid, { firebase: { sign_in_provider: 'anonymous' } });
// Forældre, der logger ind med e-mail og adgangskode eller med telefonnummer.
const medEmail = (uid, email, email_verified = true) => db(uid, { firebase: { sign_in_provider: 'password' }, email, email_verified });
const medTelefon = (uid, phone_number) => db(uid, { firebase: { sign_in_provider: 'phone' }, phone_number });

before(async () => {
  env = await initializeTestEnvironment({
    projectId: 'demo-skaermro',
    firestore: { rules: fs.readFileSync(path.join(__dirname, '..', 'firestore.rules'), 'utf8') },
  });
});

after(async () => { await env.cleanup(); });

beforeEach(async () => {
  await env.clearFirestore();
  // Far har en familie med Emma, som venter på at blive parret, og har inviteret mor.
  await env.withSecurityRulesDisabled(async (ctx) => {
    const d = ctx.firestore();
    await setDoc(doc(d, 'familier/f1'), { navn: 'Familien', foraeldre: [FAR], foraeldreNavne: { [FAR]: 'Far' }, inviterede: ['mor@gmail.com'], oprettet: NU });
    await setDoc(doc(d, 'familier/f1/boern/emma'), {
      navn: 'Emma', emoji: '👧', enhedUid: null, regler: { dagligGraense: 120 },
      parring: { kode: 'hemmelig-kode', udloeber: NU + 30 * 60 * 1000 },
    });
  });
});

async function parEmma() {
  await assertSucceeds(updateDoc(doc(telefon(), 'familier/f1/boern/emma'), {
    enhedUid: ENHED, parringsbevis: 'hemmelig-kode', parring: null, enhed: { model: 'Pixel', android: 35 },
  }));
}

test('forælderen kan læse og ændre sin familie og sine børn', async () => {
  await assertSucceeds(getDoc(doc(far(), 'familier/f1')));
  await assertSucceeds(getDoc(doc(far(), 'familier/f1/boern/emma')));
  await assertSucceeds(updateDoc(doc(far(), 'familier/f1/boern/emma'), { 'regler.dagligGraense': 60 }));
  await assertSucceeds(getDocs(query(collection(far(), 'familier'), where('foraeldre', 'array-contains', FAR))));
});

test('en fremmed kan hverken se familien eller barnet', async () => {
  await assertFails(getDoc(doc(fremmed(), 'familier/f1')));
  await assertFails(getDoc(doc(fremmed(), 'familier/f1/boern/emma')));
  await assertFails(updateDoc(doc(fremmed(), 'familier/f1/boern/emma'), { 'regler.dagligGraense': 999 }));
  await assertFails(getDoc(doc(env.unauthenticatedContext().firestore(), 'familier/f1/boern/emma')));
});

test('man kan kun oprette en familie med sig selv som forælder og ikke anonymt', async () => {
  await assertSucceeds(setDoc(doc(fremmed(), 'familier/f2'), { navn: 'Min', foraeldre: [FREMMED], inviterede: [], oprettet: NU }));
  await assertFails(setDoc(doc(fremmed(), 'familier/f3'), { navn: 'Snyd', foraeldre: [FREMMED, FAR], inviterede: [], oprettet: NU }));
  await assertFails(setDoc(doc(telefon(), 'familier/f4'), { navn: 'Anonym', foraeldre: [ENHED], inviterede: [], oprettet: NU }));
});

test('en telefon kan parres med den rigtige kode', async () => {
  await parEmma();
  // Telefonen kan nu læse sit eget dokument (reglerne) …
  await assertSucceeds(getDoc(doc(telefon(), 'familier/f1/boern/emma')));
  // … men ikke familien.
  await assertFails(getDoc(doc(telefon(), 'familier/f1')));
});

test('parring fejler med forkert kode, efter udløb, eller når barnet allerede er parret', async () => {
  await assertFails(updateDoc(doc(telefon(), 'familier/f1/boern/emma'), { enhedUid: ENHED, parringsbevis: 'gæt', parring: null }));

  await env.withSecurityRulesDisabled((ctx) => updateDoc(doc(ctx.firestore(), 'familier/f1/boern/emma'), { 'parring.udloeber': NU - 1000 }));
  await assertFails(updateDoc(doc(telefon(), 'familier/f1/boern/emma'), { enhedUid: ENHED, parringsbevis: 'hemmelig-kode', parring: null }));

  await env.withSecurityRulesDisabled((ctx) => updateDoc(doc(ctx.firestore(), 'familier/f1/boern/emma'), { 'parring.udloeber': NU + 60000 }));
  await parEmma();
  // En anden telefon kan ikke overtage barnet bagefter, heller ikke med koden.
  await assertFails(updateDoc(doc(telefon('anden-telefon'), 'familier/f1/boern/emma'), { enhedUid: 'anden-telefon', parringsbevis: 'hemmelig-kode', parring: null }));
});

test('parringen må ikke samtidig ændre reglerne', async () => {
  await assertFails(updateDoc(doc(telefon(), 'familier/f1/boern/emma'), {
    enhedUid: ENHED, parringsbevis: 'hemmelig-kode', parring: null, 'regler.dagligGraense': 999,
  }));
});

test('barnets telefon kan sende status, men ikke ændre reglerne', async () => {
  await parEmma();
  const emma = doc(telefon(), 'familier/f1/boern/emma');
  await assertSucceeds(updateDoc(emma, { status: { skaermtidMinutter: 42, opdateret: NU }, apps: [{ p: 'com.youtube', n: 'YouTube' }] }));
  await assertSucceeds(updateDoc(emma, { placering: { lat: 55.6, lng: 12.5, noejagtighed: 20, tid: NU } }));
  await assertFails(updateDoc(emma, { 'regler.dagligGraense': 999 }));
  await assertFails(updateDoc(emma, { 'regler.pauseTil': null }));
  await assertFails(updateDoc(emma, { enhedUid: null }));
  await assertFails(deleteDoc(emma));
});

test('barnets telefon kan skrive hændelser, men ikke læse eller slette dem', async () => {
  await parEmma();
  const h = collection(telefon(), 'familier/f1/boern/emma/haendelser');
  await assertSucceeds(addDoc(h, { type: 'ny_app', tekst: 'Emma har installeret TikTok', tid: NU }));
  await assertFails(addDoc(h, { type: 'ny_app', tekst: 'x', tid: NU, ekstra: 'felt' }));
  await assertFails(getDocs(h));
  // En fremmed telefon kan ikke skrive hændelser til Emma.
  await assertFails(addDoc(collection(telefon('anden-telefon'), 'familier/f1/boern/emma/haendelser'), { type: 'ny_app', tekst: 'snyd', tid: NU }));
  // Forælderen kan læse dem.
  await assertSucceeds(getDocs(collection(far(), 'familier/f1/boern/emma/haendelser')));
});

test('en hændelse kan handle om en bestemt app', async () => {
  await parEmma();
  const h = collection(telefon(), 'familier/f1/boern/emma/haendelser');
  await assertSucceeds(addDoc(h, { type: 'godkend_app', tekst: 'Emma beder om lov til at bruge Roblox.', tid: NU, pakke: 'com.roblox.client' }));
  await assertFails(addDoc(h, { type: 'godkend_app', tekst: 'x', tid: NU, pakke: 42 }));
  await assertFails(addDoc(h, { type: 'godkend_app', tekst: 'x', tid: NU, pakke: '' }));
  await assertFails(addDoc(h, { type: 'godkend_app', tekst: 'x', tid: NU, pakke: 'a'.repeat(256) }));
  // Barnet kan ikke selv svare ja.
  await assertFails(addDoc(h, { type: 'godkend_app', tekst: 'x', tid: NU, pakke: 'com.roblox.client', svar: 'ja' }));
  // Typen skal være kort.
  await assertFails(addDoc(h, { type: 'x'.repeat(41), tekst: 'x', tid: NU }));
});

test('kun forældrene kan svare på barnets anmodninger, og kun med ja eller nej', async () => {
  await parEmma();
  const ref = await addDoc(collection(telefon(), 'familier/f1/boern/emma/haendelser'),
    { type: 'butik', tekst: 'Emma beder om lov til at hente en app i Play Butik.', tid: NU, pakke: 'com.android.vending' });
  const iFar = doc(far(), ref.path);
  await assertSucceeds(updateDoc(iFar, { svar: 'ja' }));
  await assertSucceeds(updateDoc(iFar, { svar: 'nej' }));
  await assertFails(updateDoc(iFar, { svar: 'maaske' }));
  await assertFails(updateDoc(iFar, { tekst: 'ændret' }));
  await assertFails(updateDoc(iFar, { tid: NU + 1 }));
  await assertFails(updateDoc(iFar, { svar: 'ja', pakke: 'com.andet' }));
  // Barnets telefon, en anden telefon og en fremmed kan ikke svare.
  await assertFails(updateDoc(doc(telefon(), ref.path), { svar: 'ja' }));
  await assertFails(updateDoc(doc(telefon('anden-telefon'), ref.path), { svar: 'ja' }));
  await assertFails(updateDoc(doc(fremmed(), ref.path), { svar: 'ja' }));
});

test('barnets telefon kan sende app-logoer, som kun forældrene kan se', async () => {
  await parEmma();
  const billede = Bytes.fromUint8Array(new Uint8Array([82, 73, 70, 70, 1, 2, 3, 4]));
  const ikon = doc(telefon(), 'familier/f1/ikoner/com.youtube');
  await assertSucceeds(setDoc(ikon, { billede, tid: NU, barn: 'emma' }));
  await assertSucceeds(setDoc(ikon, { billede, tid: NU + 1, barn: 'emma' }));
  // Telefonen kan ikke læse logoerne, og en fremmed telefon kan ikke sende dem.
  await assertFails(getDoc(ikon));
  await assertFails(setDoc(doc(telefon('anden-telefon'), 'familier/f1/ikoner/com.tiktok'), { billede, tid: NU, barn: 'emma' }));
  await assertFails(setDoc(doc(telefon(), 'familier/f1/ikoner/com.tiktok'), { billede, tid: NU, barn: 'findes-ikke' }));
  // Kun små billeder og ingen andre felter.
  await assertFails(setDoc(ikon, { billede: 'tekst', tid: NU, barn: 'emma' }));
  await assertFails(setDoc(ikon, { billede: Bytes.fromUint8Array(new Uint8Array(40000)), tid: NU, barn: 'emma' }));
  await assertFails(setDoc(ikon, { billede, tid: NU, barn: 'emma', ekstra: 1 }));
  await assertFails(deleteDoc(ikon));
  // Forælderen kan se dem, en fremmed kan ikke.
  await assertSucceeds(getDoc(doc(far(), 'familier/f1/ikoner/com.youtube')));
  await assertFails(getDoc(doc(fremmed(), 'familier/f1/ikoner/com.youtube')));
});

test('den inviterede forælder kan tage imod invitationen og derefter se børnene', async () => {
  await assertFails(getDoc(doc(mor(), 'familier/f1/boern/emma')));
  await assertSucceeds(getDocs(query(collection(mor(), 'familier'), where('inviterede', 'array-contains', 'mor@gmail.com'))));
  await assertSucceeds(updateDoc(doc(mor(), 'familier/f1'), {
    foraeldre: [FAR, MOR], inviterede: [], foraeldreNavne: { [FAR]: 'Far', [MOR]: 'Mor' },
  }));
  await assertSucceeds(getDoc(doc(mor(), 'familier/f1/boern/emma')));
});

test('en inviteret kan ikke smide den anden forælder ud eller invitere sig selv', async () => {
  await assertFails(updateDoc(doc(mor(), 'familier/f1'), { foraeldre: [MOR], inviterede: [] }));
  await assertFails(updateDoc(doc(fremmed(), 'familier/f1'), { foraeldre: [FAR, FREMMED], inviterede: ['mor@gmail.com'] }));
  // En uden bekræftet e-mail kan ikke bruge invitationen.
  const ubekraeftet = db(MOR, { firebase: { sign_in_provider: 'google.com' }, email: 'mor@gmail.com', email_verified: false });
  await assertFails(updateDoc(doc(ubekraeftet, 'familier/f1'), { foraeldre: [FAR, MOR], inviterede: [] }));
});

test('familien kan ikke stå uden forældre', async () => {
  await assertFails(updateDoc(doc(far(), 'familier/f1'), { foraeldre: [] }));
});

test('forældre kan også logge ind med e-mail og adgangskode eller telefonnummer', async () => {
  const opret = (d, id, uid) => setDoc(doc(d, 'familier/' + id), { navn: 'Min', foraeldre: [uid], inviterede: [], oprettet: NU });
  await assertSucceeds(opret(medEmail('e-uid', 'e@eksempel.dk'), 'fe', 'e-uid'));
  await assertSucceeds(opret(medTelefon('t-uid', '+4512345678'), 'ft', 't-uid'));
  await assertSucceeds(getDoc(doc(medTelefon('t-uid', '+4512345678'), 'familier/ft')));
  // En anonym bruger er altid et barns telefon, også selv om den har et telefonnummer.
  await assertFails(opret(db('a-uid', { firebase: { sign_in_provider: 'anonymous' }, phone_number: '+4512345678' }), 'fa', 'a-uid'));
  // Andre måder at logge ind på tæller ikke som forældre.
  await assertFails(opret(db('c-uid', { firebase: { sign_in_provider: 'custom' }, email: 'c@x.dk', email_verified: true }), 'fc', 'c-uid'));
});

test('en invitation med telefonnummer kan kun bruges af den med nummeret', async () => {
  await env.withSecurityRulesDisabled(async (ctx) => {
    await updateDoc(doc(ctx.firestore(), 'familier/f1'), { inviterede: ['mor@gmail.com', '+4511223344'] });
  });
  const bedstemor = () => medTelefon('bm-uid', '+4511223344');
  const andenTelefon = () => medTelefon('x-uid', '+4599999999');
  await assertSucceeds(getDocs(query(collection(bedstemor(), 'familier'), where('inviterede', 'array-contains', '+4511223344'))));
  await assertFails(getDoc(doc(andenTelefon(), 'familier/f1')));
  await assertFails(updateDoc(doc(andenTelefon(), 'familier/f1'), { foraeldre: [FAR, 'x-uid'], inviterede: ['mor@gmail.com'] }));
  // Hun må ikke fjerne de andres invitationer …
  await assertFails(updateDoc(doc(bedstemor(), 'familier/f1'), { foraeldre: [FAR, 'bm-uid'], inviterede: [] }));
  // … kun sin egen.
  await assertSucceeds(updateDoc(doc(bedstemor(), 'familier/f1'), {
    foraeldre: [FAR, 'bm-uid'], inviterede: ['mor@gmail.com'], foraeldreNavne: { [FAR]: 'Far', 'bm-uid': 'Mormor' },
  }));
  await assertSucceeds(getDoc(doc(bedstemor(), 'familier/f1/boern/emma')));
});

test('en invitation med e-mail kræver, at e-mailen er bekræftet', async () => {
  const ubekraeftet = () => medEmail(MOR, 'mor@gmail.com', false);
  await assertFails(getDoc(doc(ubekraeftet(), 'familier/f1')));
  await assertFails(updateDoc(doc(ubekraeftet(), 'familier/f1'), { foraeldre: [FAR, MOR], inviterede: [] }));
  await assertSucceeds(updateDoc(doc(medEmail(MOR, 'mor@gmail.com'), 'familier/f1'), { foraeldre: [FAR, MOR], inviterede: [] }));
});

test('familiens dokument skal have den rigtige form', async () => {
  await assertFails(updateDoc(doc(far(), 'familier/f1'), { navn: 'x'.repeat(61) }));
  await assertFails(updateDoc(doc(far(), 'familier/f1'), { navn: '' }));
  await assertFails(updateDoc(doc(far(), 'familier/f1'), { inviterede: Array.from({ length: 11 }, (_, i) => `p${i}@x.dk`) }));
  await assertFails(updateDoc(doc(far(), 'familier/f1'), { oprettet: 1 }));
  await assertFails(updateDoc(doc(far(), 'familier/f1'), { ekstra: true }));
  await assertSucceeds(updateDoc(doc(far(), 'familier/f1'), { navn: 'Familien Hansen', inviterede: ['mor@gmail.com', '+4511223344'] }));
});
