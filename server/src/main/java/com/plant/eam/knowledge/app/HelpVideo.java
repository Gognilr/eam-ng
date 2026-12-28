package com.plant.eam.knowledge.app;

import static com.plant.eam.knowledge.app.LibraryAccess.*;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.function.BiConsumer;

/** B12 2.7。只读 ISO BMFF 目录，不解码视频，不将原件写入临时目录。 */
final class HelpVideo {
    private HelpVideo() {}

    static void requirePlayable(byte[] bytes) {
        var movie=child(ByteBuffer.wrap(bytes),"moov");
        requireDuration(child(movie,"mvhd"));
        boolean[] found={false};
        boxes(movie,(type,track)->{
            if(!"trak".equals(type))return;
            var media=child(track,"mdia");
            if(!"vide".equals(code(child(media,"hdlr"),8)))return;
            requireDuration(child(media,"mdhd"));
            var table=child(child(media,"minf"),"stbl");
            var description=child(table,"stsd");
            check(description.limit()>=8&&description.getInt(4)>0);
            int[] count={0};
            boxes(description.slice(8,description.limit()-8),(codec,sample)->{
                check(("avc1".equals(codec)||"avc3".equals(codec))&&sample.limit()>=78);
                int width=Short.toUnsignedInt(sample.getShort(24));
                int height=Short.toUnsignedInt(sample.getShort(26));
                check(width>0&&height>0&&Math.max(width,height)<=1280&&Math.min(width,height)<=720);
                check(child(sample.slice(78,sample.limit()-78),"avcC").limit()>=7);
                count[0]++;
            });
            check(count[0]==description.getInt(4));
            found[0]=true;
        });
        check(found[0]);
    }

    private static void requireDuration(ByteBuffer header){
        check(header.limit()>=20);
        int version=Byte.toUnsignedInt(header.get(0));
        check(version==0||version==1&&header.limit()>=32);
        long scale=Integer.toUnsignedLong(header.getInt(version==0?12:20));
        long duration=version==0?Integer.toUnsignedLong(header.getInt(16)):header.getLong(24);
        check(scale>0&&duration>0&&duration<=120L*scale);
    }

    private static String code(ByteBuffer data,int start){
        check(data.limit()-start>=4);
        return new String(data.array(),data.arrayOffset()+start,4,StandardCharsets.ISO_8859_1);
    }

    private static ByteBuffer child(ByteBuffer parent,String name){
        ByteBuffer[] match={null};
        boxes(parent,(type,data)->{
            if(name.equals(type)){
                check(match[0]==null);
                match[0]=data;
            }
        });
        if(match[0]==null)throw bad();
        return match[0];
    }

    private static void boxes(ByteBuffer data,BiConsumer<String,ByteBuffer> visit){
        for(int start=0;start<data.limit();){
            int remaining=data.limit()-start;
            check(remaining>=8);
            long length=Integer.toUnsignedLong(data.getInt(start));
            int prefix=8;
            if(length==1){
                check(remaining>=16);
                length=data.getLong(start+8);
                prefix=16;
            }else if(length==0)length=remaining;
            check(length>=prefix&&length<=remaining);
            visit.accept(code(data,start+4),data.slice(start+prefix,(int)length-prefix));
            start+=(int)length;
        }
    }
}
