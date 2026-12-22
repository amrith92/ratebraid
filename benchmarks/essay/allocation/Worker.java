import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;

public final class Worker {
    static final class Redis implements AutoCloseable {
        final Socket socket;
        final InputStream in;
        final OutputStream out;
        Redis(int port) throws IOException {
            socket=new Socket();
            socket.setTcpNoDelay(true);
            socket.connect(new InetSocketAddress("127.0.0.1",port),1000);
            socket.setSoTimeout(2000);
            in=new BufferedInputStream(socket.getInputStream());
            out=socket.getOutputStream();
        }
        private String line() throws IOException {
            var b=new StringBuilder();
            int c;
            while ((c=in.read())!=13) {
                if(c<0 || b.length()>512) throw new EOFException();
                b.append((char)c);
            }
            if(in.read()!=10) throw new IOException("bad RESP");
            return b.toString();
        }
        String request(String s) throws IOException {
            out.write(s.getBytes(StandardCharsets.ISO_8859_1));
            return reply();
        }
        String reply() throws IOException {
            String r=line();
            if(r.startsWith(":")) return r.substring(1);
            if(r.equals("$-1"))return null;
            if(r.startsWith("$"))return line();
            throw new IOException(r);
        }
        public void close() throws IOException {socket.close();}
    }

    static String bulk(String s) {return "$"+s.length()+"\r\n"+s+"\r\n";}
    static String binary(long key) {
        char[] c=new char[8];
        for(int i=7;i>=0;i--){c[i]=(char)(key&255);key>>>=8;}
        return new String(c);
    }
    static String eval(String sha,String hash,int tick,long key,int id,int w,String era,int period) {
        return "*10\r\n"+bulk("EVALSHA")+bulk(sha)+bulk("1")+bulk(hash)+bulk(""+tick)
            +bulk(binary(key))+bulk(""+id)+bulk(""+w)+bulk(era)+bulk(""+period);
    }

    public static void main(String[] args) throws Exception {
        String mode=args[0],era=args[3],boot=args[4],sha=args[5];
        int id=Integer.parseInt(args[1]),port=Integer.parseInt(args[2]),start=Integer.parseInt(args[6]);
        boolean pipe=mode.equals("pipe"), central=pipe||mode.equals("redis"), fixed=mode.equals("fixed");
        boolean memory=args[7].equals("memory");
        int period=memory?12800:100, slots=memory?1048576:524288;
        Redis connection=null;
        if(!central && !memory && start==0){
            Owner warm=new Owner(id,era,boot,true,0,period,slots);
            for(int i=0;i<25000;i++)warm.admit(i/20,(i+1L)*4+id,i%2);
        }
        Owner owner=central?null:new Owner(id,era,boot,fixed,start,period,slots);
        var input=new BufferedReader(new InputStreamReader(System.in));
        var out=new DataOutputStream(new BufferedOutputStream(System.out));
        out.writeLong(owner==null?0:Size.of(owner));
        out.flush();
        String command;
        while((command=input.readLine())!=null) {
            if(command.equals("size")) {
                out.writeLong(owner==null?0:Size.of(owner));
                out.flush();continue;
            }
            if(command.equals("exit"))break;
            if(command.startsWith("link")) {
                if(connection!=null)connection.close();
                connection=command.equals("link up")?new Redis(port):null;
                out.writeInt(1);out.flush();continue;
            }
            if(command.startsWith("grant ")) {
                int tick=Integer.parseInt(command.split(" ")[1]);
                long t=System.nanoTime();
                String grant=connection.request("*3\r\n"+bulk("HGET")+bulk("plan")+bulk("owner"+(id+1)));
                boolean ok=owner.install(tick,grant);
                out.writeLong(ok?System.nanoTime()-t:-1);out.flush();continue;
            }
            String[] f=command.split(" ");
            int tick=Integer.parseInt(f[0]),n=Integer.parseInt(f[1]),seed=Integer.parseInt(f[2]);
            boolean biased=f[3].equals("1");
            boolean warm=tick<0;
            int time=warm?tick+1000:tick;
            int[] result=new int[n];
            long[] ns=new long[n],end=new long[n];
            if(pipe && connection!=null) {
                long started=System.nanoTime();
                var requests=new StringBuilder();
                for(int j=0;j<n;j++) {
                    int offset=j%10==9?j-1:j;
                    long key=(((time*160L+offset+seed*177L)%32768)+1)*4+id;
                    int wh=biased?((j&3)==3?1:0):((j+tick+seed+id)&1);
                    requests.append(eval(sha,warm?"warm":"ledger",time,key,id,wh,era,period));
                }
                connection.out.write(requests.toString().getBytes(StandardCharsets.ISO_8859_1));
                for(int j=0;j<n;j++) {
                    result[j]=Integer.parseInt(connection.reply());
                    end[j]=System.nanoTime();
                    ns[j]=end[j]-started;
                }
            } else for(int j=0;j<n;j++) {
                int offset=j%10==9?j-1:j;
                long k=(memory?time*25L+j:((time*160L+offset+seed*177L)%32768))+1;
                long key=k*4+id;
                int warehouse=biased?((j&3)==3?1:0):((j+tick+seed+id)&1);
                long before=System.nanoTime();
                if(central) {
                    result[j]=connection==null?-1:Integer.parseInt(connection.request(
                        eval(sha,warm?"warm":"ledger",time,key,id,warehouse,era,period)));
                } else result[j]=owner.admit(time,key,warehouse);
                end[j]=System.nanoTime();
                ns[j]=end[j]-before;
            }
            for(int j=0;j<n;j++) {
                out.writeByte(result[j]);out.writeLong(ns[j]);out.writeLong(end[j]);
            }
            out.flush();
        }
        if(connection!=null)connection.close();
    }
}
