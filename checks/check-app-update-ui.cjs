// Retain the CI entrypoint, execute the replacement action from production source.
const fs=require('node:fs'),path=require('node:path'),assert=require('node:assert/strict'),{spawnSync}=require('node:child_process');
const root=path.join(__dirname,'..'),src=fs.readFileSync(path.join(root,'app/src/main/java/com/muse/workspace/mobile/MainActivity.java'),'utf8');
const start=src.indexOf('@Override public void openSourceProject()'),end=src.indexOf('private void importedAccounts()',start);
assert.ok(start>0&&end>start);const method=src.slice(start,end).replace('@Override ','');
const out=path.join(root,'app/build/updateUiChecks');fs.mkdirSync(out,{recursive:true});
fs.writeFileSync(path.join(out,'ProjectLinkHarness.java'),
 'class ProjectLinkHarness { static final class Intent { static String ACTION_VIEW="view",CATEGORY_BROWSABLE="browsable";String action,url,category;Intent(String a,String u){action=a;url=u;}Intent addCategory(String c){category=c;return this;} } static final class Uri {static String parse(String s){return s;}} Intent launched;boolean fail;String notice;void startActivity(Intent i){if(fail)throw new android.content.ActivityNotFoundException();launched=i;}void message(String s){notice=s;} '+method+
 ' public static void main(String[] args){ProjectLinkHarness h=new ProjectLinkHarness();h.openSourceProject();if(!h.launched.url.equals("https://github.com/Kongbai333/muse-android")||!h.launched.action.equals("view")||!h.launched.category.equals("browsable"))throw new AssertionError("fixed external link");h.fail=true;h.openSourceProject();if(h.notice==null)throw new AssertionError("unavailable browser");System.out.println("Production external repository action: fixed HTTPS Intent and unavailable-browser handling passed.");}}');
const stub=path.join(out,'android/content');fs.mkdirSync(stub,{recursive:true});fs.writeFileSync(path.join(stub,'ActivityNotFoundException.java'),'package android.content;public class ActivityNotFoundException extends RuntimeException{}');
const jdk=process.env.JAVA_HOME,ext=process.platform==='win32'?'.exe':'';
for(const [tool,args] of [['javac',['-encoding','UTF-8','-d',out,path.join(stub,'ActivityNotFoundException.java'),path.join(out,'ProjectLinkHarness.java')]],['java',['-cp',out,'ProjectLinkHarness']]]){
 const r=spawnSync(jdk?path.join(jdk,'bin',tool+ext):tool,args,{encoding:'utf8'});process.stdout.write(r.stdout||'');process.stderr.write(r.stderr||'');if(r.status!==0)process.exit(r.status||1);
}
