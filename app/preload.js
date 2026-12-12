'use strict';
const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('api', {
  state: () => ipcRenderer.invoke('state'),
  preview: (url) => ipcRenderer.invoke('preview', url),
  install: (payload) => ipcRenderer.invoke('install', payload),
  remove: (id) => ipcRenderer.invoke('remove', id),
  launch: (id) => ipcRenderer.invoke('launch', id),
  close: () => ipcRenderer.send('window:close'),
});
