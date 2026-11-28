const {test}=require('node:test');const assert=require('node:assert/strict');const fs=require('node:fs');const path=require('node:path');
const base=path.join(__dirname,'../app/src/main/java/com/muse/workspace/mobile');const read=n=>fs.readFileSync(path.join(base,n),'utf8');
test('open source uses a fixed public HTTPS URL in the external browser',()=>{
 const main=read('MainActivity.java'),start=main.indexOf('@Override public void openSourceProject()'),end=main.indexOf('private void importedAccounts()',start),entry=main.slice(start,end);
 assert.ok(start>0);for(const word of ['Intent.ACTION_VIEW','Intent.CATEGORY_BROWSABLE','https://github.com/Kongbai333/muse-android','ActivityNotFoundException'])assert.ok(entry.includes(word),word);
 assert.doesNotMatch(entry,/CookieManager|ProxySettings|ProxySecrets|Authorization|access_token|loadUrl|putExtra/);
});
test('no startup updater or retained download/install implementation',()=>{
 const main=read('MainActivity.java'),sidebar=read('AccountSidebar.java');assert.doesNotMatch(main,/AppUpdate|updater|checkForUpdates/);
 assert.ok(sidebar.includes('开源项目')&&sidebar.includes('host::openSourceProject'));assert.ok(!sidebar.includes('检查更新'));
 assert.deepEqual(fs.readdirSync(base).filter(n=>n.startsWith('AppUpdate')),[]);
});
test('APK install capability and receiver are absent; common permissions survive',()=>{
 const manifest=fs.readFileSync(path.join(__dirname,'../app/src/main/AndroidManifest.xml'),'utf8');assert.doesNotMatch(manifest,/REQUEST_INSTALL_PACKAGES|AppUpdateInstallReceiver/);
 for(const permission of ['INTERNET','RECORD_AUDIO','MODIFY_AUDIO_SETTINGS'])assert.ok(manifest.includes(permission));
 assert.ok(read('MainActivity.java').includes('transferUi.onActivityResult'));assert.ok(read('MainActivity.java').includes('WebViewFeature.MULTI_PROFILE'));
});
test('system WebView compatibility guidance remains distinct from app updates',()=>{
 assert.ok(read('AccountSidebar.java').includes('更新 Android System WebView 或 Chrome'));
 assert.ok(read('MuseWeb.java').includes('更新 Android System WebView'));
 const readme=fs.readFileSync(path.join(__dirname,'../README.md'),'utf8');assert.ok(readme.includes('不再检查、下载或安装应用更新'));assert.ok(readme.includes('覆盖安装'));
});
