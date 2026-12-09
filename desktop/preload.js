'use strict';

const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('mc', {
  setToken: (token) => ipcRenderer.send('mc:token', token),
  openExternal: (url) => ipcRenderer.send('mc:open-external', url),
  saveBlob: (name, base64) => ipcRenderer.invoke('mc:save-blob', name, base64),
  info: () => ipcRenderer.invoke('mc:app-info')
});
