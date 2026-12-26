package club.daishenghui.linefacet;
import android.content.*;import android.database.*;import android.net.Uri;import android.os.ParcelFileDescriptor;import android.provider.OpenableColumns;
import java.io.*;

/** Read-only access to a downloaded update for the system installer. Not exported; access is granted per launch. */
public final class ApkProvider extends ContentProvider {
    static final String TYPE="application/vnd.android.package-archive";
    static File directory(Context c){File d=new File(c.getCacheDir(),"updates");d.mkdirs();return d;}
    static Uri uri(Context c,File f){return new Uri.Builder().scheme("content").authority(c.getPackageName()+".update").appendPath(f.getName()).build();}
    private File file(Uri uri)throws FileNotFoundException{String name=uri.getLastPathSegment();if(!UpdateInfo.validName(name))throw new FileNotFoundException();File f=new File(directory(getContext()),name);if(!f.isFile())throw new FileNotFoundException();return f;}
    @Override public boolean onCreate(){return true;}
    @Override public String getType(Uri uri){return TYPE;}
    @Override public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{if(!"r".equals(mode))throw new FileNotFoundException("只读");return ParcelFileDescriptor.open(file(uri),ParcelFileDescriptor.MODE_READ_ONLY);}
    @Override public Cursor query(Uri uri,String[] columns,String where,String[] args,String order){
        String[] names=columns==null?new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE}:columns;MatrixCursor c=new MatrixCursor(names);
        try{File f=file(uri);Object[] row=new Object[names.length];for(int i=0;i<names.length;i++)row[i]=OpenableColumns.DISPLAY_NAME.equals(names[i])?f.getName():OpenableColumns.SIZE.equals(names[i])?(Object)f.length():null;c.addRow(row);}catch(FileNotFoundException ignored){}
        return c;
    }
    @Override public Uri insert(Uri uri,ContentValues v){throw new UnsupportedOperationException();}
    @Override public int delete(Uri uri,String where,String[] args){throw new UnsupportedOperationException();}
    @Override public int update(Uri uri,ContentValues v,String where,String[] args){throw new UnsupportedOperationException();}
}
