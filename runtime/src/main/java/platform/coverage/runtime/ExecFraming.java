package platform.coverage.runtime;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;

/** Raw validity boundary, without probe allocation or merge-only resource restrictions. */
final class ExecFraming {
    static void validate(byte[] bytes) throws Exception {
        if(bytes.length<5 || bytes.length>32*1024*1024) throw new IOException("invalid_original_exec");
        DataInputStream input=new DataInputStream(new ByteArrayInputStream(bytes));
        if(input.readUnsignedByte()!=1 || input.readUnsignedShort()!=0xc0c0 || input.readUnsignedShort()!=0x1007)
            throw new IOException("invalid_original_exec");
        boolean session=false;
        while(input.available()>0) {
            int block=input.readUnsignedByte();
            if(block==1) {
                if(input.readUnsignedShort()!=0xc0c0 || input.readUnsignedShort()!=0x1007) throw new IOException("invalid_original_exec");
            } else if(block==0x10) {
                if(input.readUTF().isEmpty()) throw new IOException("invalid_original_session");
                long start=input.readLong(),end=input.readLong();
                if(start<0 || end<start) throw new IOException("invalid_original_session");
                session=true;
            } else if(block==0x11) {
                input.readLong();if(input.readUTF().isEmpty()) throw new IOException("invalid_original_class");
                long probes=0;int shift=0,value;
                do {
                    if(shift>=35) throw new IOException("invalid_original_exec");
                    value=input.readUnsignedByte();probes|=(long)(value&127)<<shift;shift+=7;
                } while((value&128)!=0);
                // Existing server raw framing limit, independent of the smaller merge budget.
                if(probes>10_000_000) throw new IOException("invalid_original_exec");
                int length=(int)((probes+7)/8);
                if(input.skipBytes(length)!=length) throw new IOException("invalid_original_exec");
            } else throw new IOException("invalid_original_exec");
        }
        if(!session) throw new IOException("invalid_original_session");
    }
}
