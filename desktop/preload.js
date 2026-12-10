'use strict';

const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('mc', {
  setToken: (token) => ipcRenderer.send('mc:token', token),
  openExternal: (url) => ipcRenderer.send('mc:open-external', url),
  saveBlob: (name, base64) => ipcRenderer.invoke('mc:save-blob', name, base64),
  info: () => ipcRenderer.invoke('mc:app-info'),
  pickMusic: () => ipcRenderer.invoke('mc:pick-music'),
  readMedia: (file) => ipcRenderer.invoke('mc:read-media', file),
  onCheckUpdate: (cb) => {
    ipcRenderer.on('mc:check-update', () => cb());
  },
  checkUpdate: (origin) => ipcRenderer.invoke('mc:update-check', origin),
  downloadUpdate: (origin, latest) => ipcRenderer.invoke('mc:update-download', origin, latest),
  installUpdate: (file) => ipcRenderer.invoke('mc:update-install', file),
  onUpdateProgress: (cb) => {
    ipcRenderer.on('mc:update-progress', (event, payload) => cb(payload));
  }
});
