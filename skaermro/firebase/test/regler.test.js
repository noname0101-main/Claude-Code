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

test('man kan kun oprette en familie med sig selv som forælder og kun med Google', async () => {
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
