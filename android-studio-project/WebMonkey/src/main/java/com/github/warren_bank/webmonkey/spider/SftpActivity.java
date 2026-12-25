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
        LinearLayout root=new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setBackgroundColor(Color.parseColor("#eef2f7")); root.setPadding(0,dp(28),0,dp(42)); if(getActionBar()!=null) getActionBar().hide();
        LinearLayout header=modernHeader("SFTP 文件","未连接"); root.addView(header);
        status=(TextView)header.getChildAt(1);
        LinearLayout cols=new LinearLayout(this); cols.setOrientation(LinearLayout.HORIZONTAL); cols.setPadding(dp(6),dp(8),dp(6),dp(6));
        LinearLayout lc=new LinearLayout(this); lc.setOrientation(LinearLayout.VERTICAL); lc.setBackground(roundBg(Color.WHITE,20)); lc.setPadding(dp(4),dp(6),dp(4),dp(4));
        leftPath=new TextView(this); leftPath.setTextColor(Color.WHITE); leftPath.setBackground(roundBg(Color.parseColor("#2b6cb0"),14)); leftPath.setPadding(dp(12),dp(9),dp(12),dp(9)); leftPath.setTextSize(12); leftPath.setSingleLine(true); leftPath.setEllipsize(android.text.TextUtils.TruncateAt.END); lc.addView(leftPath);
        leftList=new ListView(this); leftList.setDivider(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)); leftList.setDividerHeight(dp(1)); leftList.setPadding(0,dp(4),0,0); lc.addView(leftList,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout rc=new LinearLayout(this); rc.setOrientation(LinearLayout.VERTICAL); rc.setBackground(roundBg(Color.WHITE,20)); rc.setPadding(dp(4),dp(6),dp(4),dp(4));
        rightPath=new TextView(this); rightPath.setTextColor(Color.WHITE); rightPath.setBackground(roundBg(Color.parseColor("#276749"),14)); rightPath.setPadding(dp(12),dp(9),dp(12),dp(9)); rightPath.setTextSize(12); rightPath.setSingleLine(true); rightPath.setEllipsize(android.text.TextUtils.TruncateAt.END); rightPath.setText("远程  未连接"); rc.addView(rightPath);
        rightList=new ListView(this); rightList.setDivider(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)); rightList.setDividerHeight(dp(1)); rightList.setPadding(0,dp(4),0,0); rc.addView(rightList,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout.LayoutParams llp=new LinearLayout.LayoutParams(0,-1,1); llp.rightMargin=dp(5); cols.addView(lc,llp);
        LinearLayout.LayoutParams rlp=new LinearLayout.LayoutParams(0,-1,1); rlp.leftMargin=dp(5); cols.addView(rc,rlp);
        root.addView(cols,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout bar=new LinearLayout(this); bar.setOrientation(LinearLayout.HORIZONTAL); bar.setBackground(roundBg(Color.WHITE,20)); bar.setPadding(dp(10),dp(8),dp(10),dp(8));
        LinearLayout.LayoutParams barLp=new LinearLayout.LayoutParams(-1,-2); barLp.leftMargin=dp(10); barLp.rightMargin=dp(10); root.addView(bar,barLp);
        TextView conn=modernButton("连接SFTP",true); conn.setPadding(0,dp(10),0,dp(10)); conn.setOnClickListener(v->showConnect());
        TextView up=modernButton("复制",false); up.setBackground(roundBg(Color.parseColor("#eef2f7"),16)); up.setPadding(0,dp(10),0,dp(10)); up.setOnClickListener(v->copySel());
        TextView down=modernButton("粘贴",false); down.setBackground(roundBg(Color.parseColor("#eef2f7"),16)); down.setPadding(0,dp(10),0,dp(10)); down.setOnClickListener(v->pasteSel());
        LinearLayout.LayoutParams b1=new LinearLayout.LayoutParams(0,-2,1); b1.rightMargin=dp(8); bar.addView(conn,b1);
        LinearLayout.LayoutParams b2=new LinearLayout.LayoutParams(0,-2,1); b2.rightMargin=dp(8); bar.addView(up,b2);
        bar.addView(down,new LinearLayout.LayoutParams(0,-2,1));
        setContentView(root);
        leftList.setOnItemClickListener((p,v,i,id)->{ File f=localFiles.get(i); if(f.isDirectory()){localDir=f;refreshLocal();} else { selectedLocal=f; viewLocal(f); } });
        rightList.setOnItemClickListener((p,v,i,id)->{ ChannelSftp.LsEntry e=remoteFiles.get(i); if(e.getAttrs().isDir()){ goRemote(e.getFilename()); } else { selectedRemote=e; viewRemote(e); } });
        refreshLocal();
        leftList.setOnItemLongClickListener((p,v,i,id)->{ selectedLocal=localFiles.get(i); selectedRemote=null; showFileMenu(true); return true; });
        rightList.setOnItemLongClickListener((p,v,i,id)->{ selectedRemote=remoteFiles.get(i); selectedLocal=null; showFileMenu(false); return true; });
        showConnect();
    }
    void showFileMenu(boolean local){ String name=local?selectedLocal.getName():selectedRemote.getFilename();
        new AlertDialog.Builder(this).setTitle(name).setItems(new String[]{"复制","粘贴到对面","删除","重命名"},(d,w)->{
            if(w==0) copySel(); else if(w==1){ copySel(); pasteSel(); } else if(w==2) deleteSel(local); else renameSel(local);
        }).show(); }
    void deleteSel(boolean local){ new Thread(()->{ try{ if(local) selectedLocal.delete(); else sftp.rm(remoteDir+"/"+selectedRemote.getFilename()); runOnUiThread(()->{refreshLocal();refreshRemote();}); }catch(Exception e){} }).start(); }
    void renameSel(boolean local){ EditText e=new EditText(this); e.setText(local?selectedLocal.getName():selectedRemote.getFilename());
        new AlertDialog.Builder(this).setTitle("重命名").setView(e).setPositiveButton("确定",(d,w)->new Thread(()->{ try{ if(local) selectedLocal.renameTo(new File(selectedLocal.getParent(),e.getText().toString())); else sftp.rename(remoteDir+"/"+selectedRemote.getFilename(),remoteDir+"/"+e.getText().toString()); runOnUiThread(()->{refreshLocal();refreshRemote();}); }catch(Exception ex){} }).start()).setNegativeButton("取消",null).show(); }
    String fmtSize(long n){ if(n<1024) return n+"B"; if(n<1024*1024) return String.format("%.2fK",n/1024.0); if(n<1024*1024*1024) return String.format("%.2fM",n/1048576.0); return String.format("%.2fG",n/1073741824.0); }
    String fmtDate(long ms){ return new java.text.SimpleDateFormat("yy-MM-dd HH:mm").format(new java.util.Date(ms)); }
    ArrayAdapter<String> whiteAdapter(List<String> n,List<String> subs){ return new ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,n){ public View getView(int i,View v,ViewGroup g){ String raw=getItem(i); boolean dir=raw.startsWith("📁"); String name=raw.length()>3?raw.substring(3):raw;
        LinearLayout row=new LinearLayout(getContext()); row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(android.view.Gravity.CENTER_VERTICAL); row.setPadding(dp(4),dp(5),dp(4),dp(5));
        TextView icon=new TextView(getContext()); icon.setText(dir?"夹":"文"); icon.setGravity(android.view.Gravity.CENTER); icon.setTextSize(13); icon.setTypeface(null,android.graphics.Typeface.BOLD); icon.setTextColor(Color.WHITE);
        icon.setBackground(roundBg(Color.parseColor(dir?"#333333":"#5b7a8c"),8));
        row.addView(icon,new LinearLayout.LayoutParams(dp(36),dp(36)));
        LinearLayout texts=new LinearLayout(getContext()); texts.setOrientation(LinearLayout.VERTICAL); texts.setPadding(dp(8),0,0,0);
        TextView t=new TextView(getContext()); t.setText(name); t.setTextColor(Color.parseColor("#111827")); t.setTextSize(15); t.setSingleLine(true); t.setEllipsize(android.text.TextUtils.TruncateAt.END); texts.addView(t);
        TextView sub=new TextView(getContext()); sub.setText(i<subs.size()?subs.get(i):""); sub.setTextColor(Color.parseColor("#6b7280")); sub.setTextSize(11); sub.setSingleLine(true); texts.addView(sub);
        row.addView(texts,new LinearLayout.LayoutParams(0,-2,1));
        return row; } }; }
    void viewLocal(File f){ new AlertDialog.Builder(this).setTitle(f.getName()).setItems(new String[]{"文本打开"},(d,w)->{ try{ String t=new String(java.nio.file.Files.readAllBytes(f.toPath())); showText(f.getName(),t); }catch(Exception e){} }).show(); }
    void viewRemote(ChannelSftp.LsEntry e){ new AlertDialog.Builder(this).setTitle(e.getFilename()).setItems(new String[]{"文本打开"},(d,w)->new Thread(()->{ try{ java.io.ByteArrayOutputStream o=new java.io.ByteArrayOutputStream(); sftp.get(remoteDir+"/"+e.getFilename(),o); runOnUiThread(()->showText(e.getFilename(),o.toString())); }catch(Exception ex){} }).start()).show(); }
    void showText(String title,String t){ TextView tv=new TextView(this); tv.setText(t); tv.setTextSize(12); ScrollView sv=new ScrollView(this); sv.addView(tv); new AlertDialog.Builder(this).setTitle(title).setView(sv).setPositiveButton("关闭",null).show(); }
    void refreshLocal(){ leftPath.setText("本地  "+localDir.getAbsolutePath()); File[] fs=localDir.listFiles(); localFiles.clear(); if(localDir.getParentFile()!=null) localFiles.add(localDir.getParentFile()); if(fs!=null){Arrays.sort(fs,(a,c)->a.getName().compareToIgnoreCase(c.getName())); for(File f:fs) if(!f.getName().startsWith(".")) localFiles.add(f);}
        List<String> names=new ArrayList<>(); List<String> subs=new ArrayList<>();
        for(int i=0;i<localFiles.size();i++){ File f=localFiles.get(i); names.add((f.isDirectory()?"📁 ":"📄 ")+(i==0&&localDir.getParentFile()!=null?"..":f.getName())); subs.add(fmtDate(f.lastModified())+(f.isDirectory()?"":"  "+fmtSize(f.length()))); }
        leftList.setAdapter(whiteAdapter(names,subs)); }
    void refreshRemote(){ if(sftp==null) return; new Thread(()->{ try{ Vector<ChannelSftp.LsEntry> v=sftp.ls(remoteDir); remoteFiles.clear(); for(ChannelSftp.LsEntry e:v) if(!e.getFilename().startsWith(".")||e.getFilename().equals("..")) remoteFiles.add(e); List<String> names=new ArrayList<>(); List<String> subs=new ArrayList<>();
        for(ChannelSftp.LsEntry e:remoteFiles){ names.add((e.getAttrs().isDir()?"📁 ":"📄 ")+e.getFilename()); subs.add(fmtDate(e.getAttrs().getMTime()*1000L)+(e.getAttrs().isDir()?"":"  "+fmtSize(e.getAttrs().getSize()))); }
        runOnUiThread(()->{rightPath.setText("远程  "+remoteDir); rightList.setAdapter(whiteAdapter(names,subs));}); }catch(Exception e){ runOnUiThread(()->status.setText("远程失败 "+e.getMessage())); } }).start(); }

    void goRemote(String name){ if(sftp==null) return; new Thread(()->{ try{ sftp.cd(name); remoteDir=sftp.pwd(); refreshRemote(); }catch(Exception e){ runOnUiThread(()->status.setText("远程失败 "+e.getMessage())); } }).start(); }
    String profileLabel(String line){ String[] f=line.split("\\|",-1);
        if(f.length>=5) return f[0].isEmpty()?f[1]:f[0]+"  ("+f[1]+")";
        return f.length>0?f[0]:line; }
    String profileHostUser(String line){ String[] f=line.split("\\|",-1);
        if(f.length>=5) return f[1]+"|"+f[3];
        if(f.length>=4) return f[0]+"|"+f[2];
        return line; }
    void connectProfile(String line){ String[] f=line.split("\\|",-1);
        try{
            if(f.length>=5){ String pw=f[4].startsWith("b64:")?new String(android.util.Base64.decode(f[4].substring(4),android.util.Base64.NO_WRAP),"UTF-8"):f[4];
                connect(f[0].isEmpty()?f[1]:f[0],f[1],Integer.parseInt(f[2]),f[3],pw); }
            else if(f.length>=4) connect(f[0],f[0],Integer.parseInt(f[1]),f[2],f[3]);
        }catch(Exception e){ status.setText("服务器记录损坏"); } }
int dp(int v){ return (int)(v*getResources().getDisplayMetrics().density+0.5f); }
    android.graphics.drawable.GradientDrawable roundBg(int color,int radius){ android.graphics.drawable.GradientDrawable g=new android.graphics.drawable.GradientDrawable(); g.setColor(color); g.setCornerRadius(dp(radius)); return g; }
    android.graphics.drawable.GradientDrawable roundStroke(int color,int radius,int stroke){ android.graphics.drawable.GradientDrawable g=roundBg(color,radius); g.setStroke(dp(1),stroke); return g; }
    LinearLayout modernHeader(String title,String sub){ LinearLayout h=new LinearLayout(this); h.setOrientation(LinearLayout.VERTICAL); h.setPadding(dp(24),dp(20),dp(24),dp(18));
        android.graphics.drawable.GradientDrawable g=new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,new int[]{Color.parseColor("#2563eb"),Color.parseColor("#0ea5b7")});
        float r=dp(24); g.setCornerRadii(new float[]{r,r,r,r,0,0,0,0}); h.setBackground(g);
        TextView t=new TextView(this); t.setText(title); t.setTextColor(Color.WHITE); t.setTextSize(20); t.setTypeface(null,android.graphics.Typeface.BOLD); h.addView(t);
        TextView s2=new TextView(this); s2.setText(sub); s2.setTextColor(Color.parseColor("#dbeafe")); s2.setTextSize(13); s2.setPadding(0,dp(4),0,0); h.addView(s2);
        return h; }
    AlertDialog modernDialog(LinearLayout card){ AlertDialog d=new AlertDialog.Builder(this).setView(card).create();
        if(d.getWindow()!=null){ d.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)); }
        d.show();
        if(d.getWindow()!=null){ d.getWindow().setLayout((int)(getResources().getDisplayMetrics().widthPixels*0.92f),-2); }
        return d; }
    TextView modernButton(String text,boolean primary){ TextView b=new TextView(this); b.setText(text); b.setGravity(android.view.Gravity.CENTER); b.setTextSize(16); b.setPadding(0,dp(14),0,dp(14));
        if(primary){ b.setTextColor(Color.WHITE); b.setTypeface(null,android.graphics.Typeface.BOLD);
            android.graphics.drawable.GradientDrawable g=new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,new int[]{Color.parseColor("#2563eb"),Color.parseColor("#0ea5b7")});
            g.setCornerRadius(dp(16)); b.setBackground(g); }
        else b.setTextColor(Color.parseColor("#6b7280"));
        return b; }
    String[] profileParts(String line){ String[] f=line.split("\\|",-1);
        if(f.length>=5) return new String[]{f[0].isEmpty()?f[1]:f[0],f[1],f[3]};
        if(f.length>=4) return new String[]{f[0],f[0],f[2]};
        return new String[]{line,"",""}; }

    void confirmDeleteProfile(String line,AlertDialog[] picker){ String[] parts=profileParts(line);
        LinearLayout card=new LinearLayout(this); card.setOrientation(LinearLayout.VERTICAL); card.setBackground(roundBg(Color.WHITE,24));
        card.addView(modernHeader("删除服务器",parts[0]+"  ("+parts[1]+")"));
        LinearLayout body=new LinearLayout(this); body.setOrientation(LinearLayout.VERTICAL); body.setPadding(dp(20),dp(16),dp(20),dp(8)); card.addView(body);
        TextView msg=new TextView(this); msg.setText("删除后这个连接记录就没了，服务器上的文件不受影响。"); msg.setTextColor(Color.parseColor("#374151")); msg.setTextSize(14); body.addView(msg);
        final AlertDialog[] holder=new AlertDialog[1];
        TextView go=modernButton("删除",true); go.setBackground(roundBg(Color.parseColor("#dc2626"),16));
        LinearLayout.LayoutParams glp=new LinearLayout.LayoutParams(-1,-2); glp.topMargin=dp(18); body.addView(go,glp);
        go.setOnClickListener(v->{ SharedPreferences sp=getPreferences(MODE_PRIVATE);
            String saved=sp.getString("profiles",""); StringBuilder keep=new StringBuilder();
            for(String l:saved.split("\n")){ if(!l.equals(line)){ if(keep.length()>0) keep.append("\n"); keep.append(l); } }
            sp.edit().putString("profiles",keep.toString()).apply();
            if(holder[0]!=null) holder[0].dismiss();
            if(picker[0]!=null) picker[0].dismiss();
            status.setText("已删除 "+parts[0]);
            if(keep.length()>0) showConnect(); });
        TextView cancel=modernButton("取消",false); cancel.setOnClickListener(v->{ if(holder[0]!=null) holder[0].dismiss(); }); body.addView(cancel);
        holder[0]=modernDialog(card); }
    void showConnect(){ SharedPreferences sp=getPreferences(MODE_PRIVATE);
        String saved=sp.getString("profiles","");
        if(saved.isEmpty()){ showConnectForm(); return; }
        String[] items=saved.split("\n");
        LinearLayout card=new LinearLayout(this); card.setOrientation(LinearLayout.VERTICAL); card.setBackground(roundBg(Color.WHITE,24));
        card.addView(modernHeader("选择 SFTP 服务器","点名称连接 · 点删除或长按删除"));
        LinearLayout body=new LinearLayout(this); body.setOrientation(LinearLayout.VERTICAL); body.setPadding(dp(20),dp(18),dp(20),dp(8));
        ScrollView sv=new ScrollView(this); sv.addView(body); card.addView(sv);
        final AlertDialog[] holder=new AlertDialog[1];
        for(String line:items){ String[] parts=profileParts(line);
            LinearLayout row=new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setPadding(dp(16),dp(14),dp(16),dp(14)); row.setBackground(roundStroke(Color.parseColor("#f7fafd"),16,Color.parseColor("#e2eaf3")));
            TextView icon=new TextView(this); icon.setText("S"); icon.setGravity(android.view.Gravity.CENTER); icon.setTextColor(Color.parseColor("#2563eb")); icon.setTextSize(17); icon.setTypeface(null,android.graphics.Typeface.BOLD);
            android.graphics.drawable.GradientDrawable oval=new android.graphics.drawable.GradientDrawable(); oval.setShape(android.graphics.drawable.GradientDrawable.OVAL); oval.setColor(Color.parseColor("#dbeafe")); icon.setBackground(oval);
            row.addView(icon,new LinearLayout.LayoutParams(dp(42),dp(42)));
            LinearLayout texts=new LinearLayout(this); texts.setOrientation(LinearLayout.VERTICAL); texts.setPadding(dp(14),0,0,0);
            TextView nm=new TextView(this); nm.setText(parts[0]); nm.setTextColor(Color.parseColor("#111827")); nm.setTextSize(17); nm.setTypeface(null,android.graphics.Typeface.BOLD); texts.addView(nm);
            TextView sub=new TextView(this); sub.setText(parts[2].isEmpty()?parts[1]:parts[1]+" · "+parts[2]); sub.setTextColor(Color.parseColor("#6b7280")); sub.setTextSize(13); texts.addView(sub);
            row.addView(texts,new LinearLayout.LayoutParams(0,-2,1));
            TextView del=new TextView(this); del.setText("删除"); del.setTextColor(Color.parseColor("#dc2626")); del.setTextSize(13); del.setPadding(dp(10),dp(8),dp(2),dp(8));
            del.setOnClickListener(v->confirmDeleteProfile(line,holder));
            row.addView(del);
            TextView chev=new TextView(this); chev.setText("›"); chev.setTextColor(Color.parseColor("#9ca3af")); chev.setTextSize(24); row.addView(chev);
            row.setOnClickListener(v->{ if(holder[0]!=null) holder[0].dismiss(); connectProfile(line); });
            row.setOnLongClickListener(v->{ confirmDeleteProfile(line,holder); return true; });
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2); lp.bottomMargin=dp(12); body.addView(row,lp); }
        TextView add=modernButton("＋ 新建服务器",true); add.setOnClickListener(v->{ if(holder[0]!=null) holder[0].dismiss(); showConnectForm(); }); body.addView(add);
        TextView cancel=modernButton("取消",false); cancel.setOnClickListener(v->{ if(holder[0]!=null) holder[0].dismiss(); }); body.addView(cancel);
        holder[0]=modernDialog(card); }
    EditText modernInput(LinearLayout body,String label,String hint,String value,boolean multiline){ TextView lb=new TextView(this); lb.setText(label); lb.setTextColor(Color.parseColor("#374151")); lb.setTextSize(13); lb.setPadding(dp(2),dp(10),0,dp(5)); body.addView(lb);
        EditText e=new EditText(this); e.setHint(hint); e.setText(value); e.setTextColor(Color.parseColor("#111827")); e.setHintTextColor(Color.parseColor("#9ca3af")); e.setTextSize(15);
        e.setPadding(dp(14),dp(11),dp(14),dp(11)); e.setBackground(roundStroke(Color.parseColor("#f7fafd"),14,Color.parseColor("#e2eaf3")));
        if(multiline){ e.setSingleLine(false); e.setMinLines(2); } else e.setSingleLine(true);
        body.addView(e,new LinearLayout.LayoutParams(-1,-2)); return e; }
    void showConnectForm(){ SharedPreferences sp=getPreferences(MODE_PRIVATE);
        LinearLayout card=new LinearLayout(this); card.setOrientation(LinearLayout.VERTICAL); card.setBackground(roundBg(Color.WHITE,24));
        card.addView(modernHeader("新建 SFTP 服务器","名称用来区分不同的服务器"));
        LinearLayout body=new LinearLayout(this); body.setOrientation(LinearLayout.VERTICAL); body.setPadding(dp(20),dp(6),dp(20),dp(8));
        ScrollView sv=new ScrollView(this); sv.addView(body); card.addView(sv);
        EditText name=modernInput(body,"名称","如 甲骨文66",sp.getString("name",""),false);
        EditText host=modernInput(body,"主机","IP 或域名",sp.getString("h",""),false);
        EditText port=modernInput(body,"端口","22",sp.getString("p","22"),false);
        EditText user=modernInput(body,"用户","ubuntu",sp.getString("u",""),false);
        EditText pass=modernInput(body,"密码 / 私钥","密码，或直接粘贴私钥内容",sp.getString("pw",""),true);
        pass.setInputType(129);
        final AlertDialog[] holder=new AlertDialog[1];
        TextView go=modernButton("连接",true);
        LinearLayout.LayoutParams glp=new LinearLayout.LayoutParams(-1,-2); glp.topMargin=dp(18); body.addView(go,glp);
        go.setOnClickListener(v->{
            String nm=name.getText().toString().trim().replace("|"," ").replace("\n"," ");
            if(nm.isEmpty()) nm=host.getText().toString().trim();
            String enc="b64:"+android.util.Base64.encodeToString(pass.getText().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8),android.util.Base64.NO_WRAP);
            String prof=nm+"|"+host.getText().toString().trim()+"|"+port.getText().toString().trim()+"|"+user.getText().toString().trim()+"|"+enc;
            String old=sp.getString("profiles",""); StringBuilder keep=new StringBuilder();
            if(!old.isEmpty()) for(String line:old.split("\n")){ if(!profileHostUser(line).equals(profileHostUser(prof))){ if(keep.length()>0) keep.append("\n"); keep.append(line); } }
            if(keep.length()>0) keep.append("\n"); keep.append(prof);
            sp.edit().putString("profiles",keep.toString()).putString("name",nm).putString("h",host.getText().toString()).putString("p",port.getText().toString()).putString("u",user.getText().toString()).putString("pw",pass.getText().toString()).apply();
            if(holder[0]!=null) holder[0].dismiss();
            connect(nm,host.getText().toString().trim(),Integer.parseInt(port.getText().toString().trim()),user.getText().toString().trim(),pass.getText().toString());
        });
        TextView cancel=modernButton("取消",false); cancel.setOnClickListener(v->{ if(holder[0]!=null) holder[0].dismiss(); }); body.addView(cancel);
        holder[0]=modernDialog(card); }
    void connect(String nm,String h,int p,String u,String pw){ status.setText("连接中 "+nm+(nm.contains(h)?"":" ("+h+")")+"..."); new Thread(()->{ try{ JSch j=new JSch(); boolean key=pw.contains("PRIVATE KEY")||pw.startsWith("/"); if(pw.contains("PRIVATE KEY")) j.addIdentity("k",pw.getBytes(),null,null); else if(pw.startsWith("/")) j.addIdentity(pw); Session s=j.getSession(u,h,p); if(!key) s.setPassword(pw); s.setConfig("StrictHostKeyChecking","no"); s.connect(15000); Channel c=s.openChannel("sftp"); c.connect(); sftp=(ChannelSftp)c; remoteDir=sftp.pwd();
        runOnUiThread(()->status.setText("已连接 "+nm+(nm.contains(h)?"":" ("+h+")"))); refreshRemote(); }catch(Exception e){ runOnUiThread(()->status.setText("连接失败 "+nm+": "+e.getMessage())); } }).start(); }
    private boolean copyFromLocal; void copySel(){ copyFromLocal=selectedLocal!=null; status.setText("已复制 "+(copyFromLocal?selectedLocal.getName():(selectedRemote==null?"":selectedRemote.getFilename()))); }
    void pasteSel(){ if(copyFromLocal) upload(); else download(); }
    void upload(){ if(sftp==null||selectedLocal==null){status.setText("先选本地文件");return;} new Thread(()->{ try{ sftp.put(selectedLocal.getAbsolutePath(),remoteDir+"/"+selectedLocal.getName()); runOnUiThread(()->status.setText("上传完成")); refreshRemote(); }catch(Exception e){ runOnUiThread(()->status.setText("上传失败 "+e.getMessage())); } }).start(); }
    void download(){ if(sftp==null||selectedRemote==null){status.setText("先选远程文件");return;} new Thread(()->{ try{ sftp.get(remoteDir+"/"+selectedRemote.getFilename(),localDir.getAbsolutePath()+"/"+selectedRemote.getFilename()); runOnUiThread(()->{status.setText("下载完成");refreshLocal();}); }catch(Exception e){ runOnUiThread(()->status.setText("下载失败 "+e.getMessage())); } }).start(); }
}
