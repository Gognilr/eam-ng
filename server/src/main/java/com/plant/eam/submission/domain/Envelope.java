package com.plant.eam.submission.domain;

import java.util.*;
import java.time.*;
import java.math.BigDecimal;
import java.time.format.DateTimeFormatter;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;

/** B14 §2 声明式白名单，只有本机模拟，没有目标地址或脚本运行环境。 */
public final class Envelope {
    private Envelope(){}
    @io.swagger.v3.oas.annotations.media.Schema(name="SubmissionField")
    public record Field(String target,List<String> source,String constant,Map<String,String> codes,String format,String join){
        @com.fasterxml.jackson.annotation.JsonAnySetter
        public void unsupported(String field,Object value){throw new IllegalArgumentException("请求包含未经登记的字段");}
    }
    public static final Set<String> SOURCES=Set.of("docNo","levelCode","status","reportedAt","updatedAt","version");
    private static void check(boolean ok){if(!ok)throw new BizException(CommonErrors.BAD_REQUEST);}
    private static boolean safe(String s){return s!=null&&s.matches("[\\p{L}0-9_., /:-]{1,100}")&&!s.matches("(?i).*(script|eval|javascript|expression|exec|select).*");}
    public static void validate(List<Field> rules){
        check(rules!=null&&!rules.isEmpty()&&rules.size()<=64);
        var targets=new HashSet<String>();
        for(var f:rules){
            check(f!=null&&safe(f.target())&&f.target().matches("[a-zA-Z][a-zA-Z0-9_]{0,63}")&&targets.add(f.target()));
            var keys=f.source();
            check(keys!=null&&keys.size()<=SOURCES.size()&&keys.stream().allMatch(k->k!=null&&SOURCES.contains(k)));
            check(f.constant()==null?!keys.isEmpty():keys.isEmpty()&&safe(f.constant()));
            check(f.join()==null?keys.size()<2:keys.size()>1&&f.join().matches("[ ,，；;/_-]{1,4}"));
            if(f.codes()!=null&&!f.codes().isEmpty()){
                check(keys.size()==1&&f.codes().size()<=128);
                f.codes().forEach((k,v)->check(safe(k)&&safe(v)));
            }
            if(f.format()!=null)check(keys.size()==1&&Set.of("reportedAt","updatedAt").contains(keys.getFirst())
                &&Set.of("yyyy-MM-dd HH:mm:ss","yyyy-MM-dd","yyyyMMdd").contains(f.format()));
        }
    }
    public static Map<String,String> map(List<Field> fields,Map<String,String> source){
        validate(fields);
        var result=new TreeMap<String,String>();
        for(var f:fields){
            var parts=new ArrayList<String>();
            for(var key:f.source()){
                String value=source.get(key);
                check(value!=null&&!value.isBlank());
                if(f.format()!=null)value=OffsetDateTime.parse(value).atZoneSameInstant(ZoneId.of("Asia/Shanghai"))
                    .format(DateTimeFormatter.ofPattern(f.format()));
                if(f.codes()!=null&&!f.codes().isEmpty())value=f.codes().get(value);
                check(value!=null);
                parts.add(value);
            }
            result.put(f.target(),f.constant()!=null?f.constant():String.join(Objects.toString(f.join(),""),parts));
        }
        return result;
    }
    public static boolean trigger(String configured,String requested,boolean enabled,boolean channel){
        return enabled&&channel&&(configured.equals(requested)||Set.of("MANUAL","RETRY").contains(requested));
    }
    public static String action(String prior,String next){return prior==null?"CREATE":prior.equals(next)?"SKIP":"UPDATE";}
    public static String outcome(boolean acknowledged,int attempts,int limit){return acknowledged?"ACKED":attempts>=limit?"HOLD":"FAILED";}
}
