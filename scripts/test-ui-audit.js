#!/usr/bin/env node
'use strict';

const fs = require('fs');
const path = require('path');

const ROOT = path.resolve(__dirname, '..');
const LAYOUT_DIR = path.join(ROOT, 'app/src/main/res/layout');

function parseXmlToJsonTree(xml) {
  const clean = xml.replace(/<\?xml[\s\S]*?\?>/g, '').replace(/<!--[\s\S]*?-->/g, '');
  const root = { tag: 'ROOT', attrs: {}, children: [] };
  const stack = [root];
  const tagRegex = /<\/?([A-Za-z0-9_.]+)([^>]*?)(\/?)>/g;
  let m;
  while ((m = tagRegex.exec(clean)) !== null) {
    const raw = m[0];
    const tag = m[1];
    const attrText = m[2];
    const selfClosing = m[3] === '/';
    const isClosing = raw.startsWith('</');

    if (isClosing) {
      if (stack.length > 1) stack.pop();
      continue;
    }

    const attrs = {};
    const attrRegex = /([A-Za-z0-9_:]+)="([^"]*)"/g;
    let a;
    while ((a = attrRegex.exec(attrText)) !== null) {
      attrs[a[1]] = a[2];
    }
    const node = { tag, attrs, children: [] };
    stack[stack.length - 1].children.push(node);
    if (!selfClosing) {
      stack.push(node);
    }
  }
  return root.children[0];
}

function collectNodes(node, out = []) {
  if (!node) return out;
  out.push(node);
  for (const child of node.children) {
    collectNodes(child, out);
  }
  return out;
}

function main() {
  const layouts = {};
  for (const file of fs.readdirSync(LAYOUT_DIR).filter(f => f.endsWith('.xml'))) {
    const xml = fs.readFileSync(path.join(LAYOUT_DIR, file), 'utf8');
    layouts[file] = parseXmlToJsonTree(xml);
  }

  const mainNodes = collectNodes(layouts['activity_main.xml']);
  const mainIds = new Set(
    mainNodes
      .map(n => n.attrs['android:id'])
      .filter(Boolean)
      .map(id => id.replace('@+id/', '').replace('@id/', ''))
  );

  const requiredIds = [
    'btnBatchActions',
    'btnManageTvs',
    'chipGroupTvs',
    'cardStatus',
    'viewStatusDot',
    'tvActiveName',
    'tvActiveSubtitle',
    'btnStatusAction',
    'layoutTelemetryRow',
    'togglePadMode',
    'btnModeDpad',
    'btnModeTouchpad',
    'btnKeyboard',
    'containerDpad',
    'btnDpadUp',
    'btnDpadDown',
    'btnDpadLeft',
    'btnDpadRight',
    'btnDpadCenter',
    'containerTouchpad',
    'touchpadView',
    'btnBack',
    'btnHome',
    'btnSearch',
    'btnPower',
    'btnRewind',
    'btnPlayPause',
    'btnFastForward',
    'btnVolDown',
    'btnMute',
    'btnVolUp',
    'btnAddShortcut',
    'rvAppShortcuts',
  ];

  const missing = requiredIds.filter(id => !mainIds.has(id));
  const errors = [];
  if (missing.length) {
    errors.push(`Missing required UI IDs in activity_main.xml: ${missing.join(', ')}`);
  }

  // Verify ImageButtons have contentDescription
  for (const [file, tree] of Object.entries(layouts)) {
    for (const node of collectNodes(tree)) {
      if (node.tag === 'ImageButton' && !node.attrs['android:contentDescription']) {
        errors.push(`ImageButton missing contentDescription in ${file}: ${node.attrs['android:id']}`);
      }
    }
  }

  if (errors.length) {
    console.error('Virtual DOM UI audit FAILED:\n' + errors.map(e => ` - ${e}`).join('\n'));
    process.exit(1);
  }
  console.log(`Virtual DOM UI audit PASSED: ${Object.keys(layouts).length} layouts, ${mainIds.size} main IDs verified.`);

  // Audit Wear OS layouts
  const wearDir = path.join(ROOT, 'wear/src/main/res/layout');
  const wearLayouts = {};
  for (const file of fs.readdirSync(wearDir).filter(f => f.endsWith('.xml'))) {
    const xml = fs.readFileSync(path.join(wearDir, file), 'utf8');
    wearLayouts[file] = parseXmlToJsonTree(xml);
  }

  const wearErrors = [];
  const wearMainIds = new Set(
    collectNodes(wearLayouts['activity_wear_main.xml'])
      .map(n => n.attrs['android:id'])
      .filter(Boolean)
      .map(id => id.replace('@+id/', '').replace('@id/', ''))
  );
  if (wearMainIds.has('tvWearHeaderTv')) {
    wearErrors.push('activity_wear_main.xml must not contain global tvWearHeaderTv overlay');
  }

  const wearRemoteIds = new Set(
    collectNodes(wearLayouts['page_wear_remote.xml'])
      .map(n => n.attrs['android:id'])
      .filter(Boolean)
      .map(id => id.replace('@+id/', '').replace('@id/', ''))
  );
  for (const id of ['tvWearHeaderTv', 'wearDpadContainer', 'wearTouchpadContainer', 'wearTouchpadView', 'btnWearMoreActions']) {
    if (!wearRemoteIds.has(id)) {
      wearErrors.push(`page_wear_remote.xml missing ${id}`);
    }
  }

  const actionsOrderedIds = collectNodes(wearLayouts['page_wear_actions_grid.xml'])
    .map(n => n.attrs['android:id'])
    .filter(Boolean)
    .map(id => id.replace('@+id/', '').replace('@id/', ''));
  const padIdx = actionsOrderedIds.indexOf('btnGridTogglePad');
  const mouseIdx = actionsOrderedIds.indexOf('btnGridMouse');
  const switchTvIdx = actionsOrderedIds.indexOf('btnGridSwitchTv');
  if (padIdx < 0 || mouseIdx < 0 || switchTvIdx < 0) {
    wearErrors.push('page_wear_actions_grid.xml missing btnGridTogglePad, btnGridMouse, or btnGridSwitchTv');
  } else if (padIdx > mouseIdx) {
    wearErrors.push('page_wear_actions_grid.xml must place btnGridTogglePad before btnGridMouse');
  }

  for (const [file, tree] of Object.entries(wearLayouts)) {
    for (const node of collectNodes(tree)) {
      if (node.tag === 'ImageButton' && !node.attrs['android:contentDescription']) {
        wearErrors.push(`ImageButton missing contentDescription in wear/${file}: ${node.attrs['android:id']}`);
      }
    }
  }

  if (wearErrors.length) {
    console.error('Wear Virtual DOM UI audit FAILED:\n' + wearErrors.map(e => ` - ${e}`).join('\n'));
    process.exit(1);
  }
  console.log(`Wear Virtual DOM UI audit PASSED: ${Object.keys(wearLayouts).length} layouts verified.`);
}

main();
