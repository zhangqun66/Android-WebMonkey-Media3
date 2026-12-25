package com.github.warren_bank.webmonkey.spider;
import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.os.*;
import android.view.*;
import android.widget.*;
import com.jcraft.jsch.*;
import java.io.*;
import java.util.*;
public class SftpActivity extends Activity {
    private TextView leftPath, rightPath, status;
    private ListView leftList, rightList;
    private File localDir = new File("/storage/emulated/0/Download");
    private String remoteDir = ".";
    private ChannelSftp sftp;
    private List<File> localFiles = new ArrayList<>();
    private List<ChannelSftp.LsEntry> remoteFiles = new ArrayList<>();
    private File selectedLocal; private ChannelSftp.LsEntry selectedRemote;
    protected void onCreate(Bundle b){ super.onCreate(b);
        LinearLayout root=new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setBackgroundColor(Color.WHITE); root.setPadding(0,90,0,90); if(getActionBar()!=null) getActionBar().hide();
        LinearLayout top=new LinearLayout(this);
        Button conn=new Button(this); conn.setTextColor(Color.BLACK); conn.setText("连接SFTP"); conn.setOnClickListener(v->showConnect());
        Button up=new Button(this); up.setTextColor(Color.BLACK); up.setText("上传→"); up.setOnClickListener(v->upload());
        Button down=new Button(this); down.setTextColor(Color.BLACK); down.setText("←下载"); down.setOnClickListener(v->download());
        top.addView(conn); top.addView(up); top.addView(down);
        status=new TextView(this); status.setTextColor(Color.BLACK); status.setText("未连接"); root.addView(status);
        LinearLayout cols=new LinearLayout(this); cols.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout lc=new LinearLayout(this); lc.setOrientation(LinearLayout.VERTICAL);
        leftPath=new TextView(this); leftPath.setTextColor(Color.WHITE); leftPath.setBackgroundColor(Color.parseColor("#2b6cb0")); leftPath.setPadding(12,8,12,8); leftPath.setTextSize(12); lc.addView(leftPath);
        leftList=new ListView(this); lc.addView(leftList,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout rc=new LinearLayout(this); rc.setOrientation(LinearLayout.VERTICAL);
        rightPath=new TextView(this); rightPath.setTextColor(Color.WHITE); rightPath.setBackgroundColor(Color.parseColor("#276749")); rightPath.setPadding(12,8,12,8); rightPath.setTextSize(12); rc.addView(rightPath);
        rightList=new ListView(this); rc.addView(rightList,new LinearLayout.LayoutParams(-1,0,1));
        cols.addView(lc,new LinearLayout.LayoutParams(0,-1,1)); cols.addView(rc,new LinearLayout.LayoutParams(0,-1,1));
        root.addView(cols,new LinearLayout.LayoutParams(-1,0,1)); root.addView(top);
        setContentView(root);
        leftList.setOnItemClickListener((p,v,i,id)->{ File f=localFiles.get(i); if(f.isDirectory()){localDir=f;refreshLocal();} else { selectedLocal=f; viewLocal(f); } });
        rightList.setOnItemClickListener((p,v,i,id)->{ ChannelSftp.LsEntry e=remoteFiles.get(i); if(e.getAttrs().isDir()){remoteDir=remoteDir+"/"+e.getFilename();refreshRemote();} else { selectedRemote=e; viewRemote(e); } });
        refreshLocal();
        leftList.setOnItemLongClickListener((p,v,i,id)->{ selectedLocal=localFiles.get(i); selectedRemote=null; showFileMenu(true); return true; });
        rightList.setOnItemLongClickListener((p,v,i,id)->{ selectedRemote=remoteFiles.get(i); selectedLocal=null; showFileMenu(false); return true; });
    }
    void showFileMenu(boolean local){ String name=local?selectedLocal.getName():selectedRemote.getFilename();
        new AlertDialog.Builder(this).setTitle(name).setItems(new String[]{"复制","粘贴到对面","删除","重命名"},(d,w)->{
            if(w==0) copySel(); else if(w==1){ copySel(); pasteSel(); } else if(w==2) deleteSel(local); else renameSel(local);
        }).show(); }
    void deleteSel(boolean local){ new Thread(()->{ try{ if(local) selectedLocal.delete(); else sftp.rm(remoteDir+"/"+selectedRemote.getFilename()); runOnUiThread(()->{refreshLocal();refreshRemote();}); }catch(Exception e){} }).start(); }
    void renameSel(boolean local){ EditText e=new EditText(this); e.setText(local?selectedLocal.getName():selectedRemote.getFilename());
        new AlertDialog.Builder(this).setTitle("重命名").setView(e).setPositiveButton("确定",(d,w)->new Thread(()->{ try{ if(local) selectedLocal.renameTo(new File(selectedLocal.getParent(),e.getText().toString())); else sftp.rename(remoteDir+"/"+selectedRemote.getFilename(),remoteDir+"/"+e.getText().toString()); runOnUiThread(()->{refreshLocal();refreshRemote();}); }catch(Exception ex){} }).start()).setNegativeButton("取消",null).show(); }
    ArrayAdapter<String> whiteAdapter(List<String> n){ return new ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,n){ public View getView(int i,View v,ViewGroup g){ TextView t=(TextView)super.getView(i,v,g); t.setTextColor(Color.BLACK); t.setTextSize(13); t.setPadding(8,4,8,4); return t; } }; }
    void viewLocal(File f){ new AlertDialog.Builder(this).setTitle(f.getName()).setItems(new String[]{"文本打开"},(d,w)->{ try{ String t=new String(java.nio.file.Files.readAllBytes(f.toPath())); showText(f.getName(),t); }catch(Exception e){} }).show(); }
    void viewRemote(ChannelSftp.LsEntry e){ new AlertDialog.Builder(this).setTitle(e.getFilename()).setItems(new String[]{"文本打开"},(d,w)->new Thread(()->{ try{ java.io.ByteArrayOutputStream o=new java.io.ByteArrayOutputStream(); sftp.get(remoteDir+"/"+e.getFilename(),o); runOnUiThread(()->showText(e.getFilename(),o.toString())); }catch(Exception ex){} }).start()).show(); }
    void showText(String title,String t){ TextView tv=new TextView(this); tv.setText(t); tv.setTextSize(12); ScrollView sv=new ScrollView(this); sv.addView(tv); new AlertDialog.Builder(this).setTitle(title).setView(sv).setPositiveButton("关闭",null).show(); }
    void refreshLocal(){ leftPath.setText(localDir.getAbsolutePath()); File[] fs=localDir.listFiles(); localFiles.clear(); if(localDir.getParentFile()!=null) localFiles.add(localDir.getParentFile()); if(fs!=null){Arrays.sort(fs,(a,c)->a.getName().compareToIgnoreCase(c.getName())); for(File f:fs) if(!f.getName().startsWith(".")) localFiles.add(f);}
        List<String> names=new ArrayList<>(); for(File f:localFiles) names.add((f.isDirectory()?"📁 ":"📄 ")+f.getName());
        leftList.setAdapter(whiteAdapter(names)); }
    void refreshRemote(){ if(sftp==null) return; new Thread(()->{ try{ Vector<ChannelSftp.LsEntry> v=sftp.ls(remoteDir); remoteFiles.clear(); for(ChannelSftp.LsEntry e:v) if(!e.getFilename().startsWith(".")||e.getFilename().equals("..")) remoteFiles.add(e); List<String> names=new ArrayList<>(); for(ChannelSftp.LsEntry e:remoteFiles) names.add((e.getAttrs().isDir()?"📁 ":"📄 ")+e.getFilename());
        runOnUiThread(()->{rightPath.setText(remoteDir); rightList.setAdapter(whiteAdapter(names));}); }catch(Exception e){ runOnUiThread(()->status.setText("远程失败 "+e.getMessage())); } }).start(); }
    void showConnect(){ SharedPreferences sp=getPreferences(MODE_PRIVATE);
        String saved=sp.getString("profiles","");
        if(!saved.isEmpty()){ String[] items=saved.split("\n"); new AlertDialog.Builder(this).setTitle("选择服务器").setItems(items,(d,w)->{ String[] f=items[w].split("\\|",-1); if(f.length>=4) connect(f[0],Integer.parseInt(f[1]),f[2],f[3]); }).setPositiveButton("新建",(d,w)->showConnectForm()).setNegativeButton("取消",null).show(); return; }
        showConnectForm(); }
    void showConnectForm(){ SharedPreferences sp=getPreferences(MODE_PRIVATE);
        LinearLayout l=new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL);
        EditText host=new EditText(this); host.setHint("主机"); host.setText(sp.getString("h",""));
        EditText port=new EditText(this); port.setHint("端口22"); port.setText(sp.getString("p","22"));
        EditText user=new EditText(this); user.setHint("用户"); user.setText(sp.getString("u",""));
        EditText pass=new EditText(this); pass.setHint("密码或私钥内容/路径"); pass.setSingleLine(false); pass.setInputType(129); pass.setText(sp.getString("pw",""));
        l.addView(host);l.addView(port);l.addView(user);l.addView(pass);
        new AlertDialog.Builder(this).setTitle("SFTP连接").setView(l).setPositiveButton("连接",(d,w)->{
            String prof=host.getText().toString()+"|"+port.getText().toString()+"|"+user.getText().toString()+"|"+pass.getText().toString(); String old=sp.getString("profiles",""); sp.edit().putString("profiles",old.isEmpty()?prof:old+"\n"+prof).putString("h",host.getText().toString()).putString("p",port.getText().toString()).putString("u",user.getText().toString()).putString("pw",pass.getText().toString()).apply();
            connect(host.getText().toString(),Integer.parseInt(port.getText().toString()),user.getText().toString(),pass.getText().toString());
        }).setNegativeButton("取消",null).show(); }
    void connect(String h,int p,String u,String pw){ status.setText("连接中..."); new Thread(()->{ try{ JSch j=new JSch(); boolean key=pw.contains("PRIVATE KEY")||pw.startsWith("/"); if(pw.contains("PRIVATE KEY")) j.addIdentity("k",pw.getBytes(),null,null); else if(pw.startsWith("/")) j.addIdentity(pw); Session s=j.getSession(u,h,p); if(!key) s.setPassword(pw); s.setConfig("StrictHostKeyChecking","no"); s.connect(15000); Channel c=s.openChannel("sftp"); c.connect(); sftp=(ChannelSftp)c; remoteDir=sftp.pwd();
        runOnUiThread(()->status.setText("已连接 "+h)); refreshRemote(); }catch(Exception e){ runOnUiThread(()->status.setText("连接失败 "+e.getMessage())); } }).start(); }
    private boolean copyFromLocal; void copySel(){ copyFromLocal=selectedLocal!=null; status.setText("已复制"); }
    void pasteSel(){ if(copyFromLocal) upload(); else download(); }
    void upload(){ if(sftp==null||selectedLocal==null){status.setText("先选本地文件");return;} new Thread(()->{ try{ sftp.put(selectedLocal.getAbsolutePath(),remoteDir+"/"+selectedLocal.getName()); runOnUiThread(()->status.setText("上传完成")); refreshRemote(); }catch(Exception e){ runOnUiThread(()->status.setText("上传失败 "+e.getMessage())); } }).start(); }
    void download(){ if(sftp==null||selectedRemote==null){status.setText("先选远程文件");return;} new Thread(()->{ try{ sftp.get(remoteDir+"/"+selectedRemote.getFilename(),localDir.getAbsolutePath()+"/"+selectedRemote.getFilename()); runOnUiThread(()->{status.setText("下载完成");refreshLocal();}); }catch(Exception e){ runOnUiThread(()->status.setText("下载失败 "+e.getMessage())); } }).start(); }
}
