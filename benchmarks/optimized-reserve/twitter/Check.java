package bench;
import java.nio.*;
import java.security.*;
import java.util.HexFormat;
public final class Check {
    public static void main(String[] args) throws Exception {
        for(String id:args) {
            var data=Workload.load(id);
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            var record=ByteBuffer.allocate(16);
            for(int i=0;i<data.size();i++){
                record.clear();
                record.putLong(data.time()[i]).putInt(data.tenant()[i]).putInt(data.account()[i]);
                digest.update(record.array());
            }
            System.out.println(id+" "+HexFormat.of().formatHex(digest.digest()));
        }
    }
}
