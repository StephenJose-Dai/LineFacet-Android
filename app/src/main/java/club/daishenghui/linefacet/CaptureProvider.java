package club.daishenghui.linefacet;
import android.content.*;import android.database.*;import android.net.Uri;import android.os.ParcelFileDescriptor;import android.provider.OpenableColumns;
import java.io.*;

/** The one file the camera app writes a photo into (拍摄 in a conversation). Not exported; the camera gets
 *  write access to this single address for the one capture. */
public final class CaptureProvider extends ContentProvider {
    static File file(Context c){File d=new File(c.getCacheDir(),"capture");d.mkdirs();return new File(d,"photo.jpg");}
    static Uri uri(Context c){return new Uri.Builder().scheme("content").authority(c.getPackageName()+".capture").appendPath("photo.jpg").build();}
    @Override public boolean onCreate(){return true;}
    @Override public String getType(Uri uri){return "image/jpeg";}
    @Override public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{
        if(!"photo.jpg".equals(uri.getLastPathSegment()))throw new FileNotFoundException();
        int m=mode.contains("w")?ParcelFileDescriptor.MODE_READ_WRITE|ParcelFileDescriptor.MODE_CREATE|ParcelFileDescriptor.MODE_TRUNCATE:ParcelFileDescriptor.MODE_READ_ONLY;
        return ParcelFileDescriptor.open(file(getContext()),m);
    }
    @Override public Cursor query(Uri uri,String[] columns,String where,String[] args,String order){
        String[] names=columns==null?new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE}:columns;MatrixCursor c=new MatrixCursor(names);File f=file(getContext());
        Object[] row=new Object[names.length];for(int i=0;i<names.length;i++)row[i]=OpenableColumns.DISPLAY_NAME.equals(names[i])?"photo.jpg":OpenableColumns.SIZE.equals(names[i])?(Object)f.length():null;c.addRow(row);return c;
    }
    @Override public Uri insert(Uri uri,ContentValues v){throw new UnsupportedOperationException();}
    @Override public int delete(Uri uri,String where,String[] args){throw new UnsupportedOperationException();}
    @Override public int update(Uri uri,ContentValues v,String where,String[] args){throw new UnsupportedOperationException();}
}
