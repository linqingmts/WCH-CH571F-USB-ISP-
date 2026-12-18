package wch;
import java.io.*;
import java.util.Arrays;
public class Cross {
 public static void main(String[] args)throws Exception{
  int count=0;
  try(DataInputStream in=new DataInputStream(new FileInputStream(args[0]))){
   int n;
   while((n=in.read())>=0){
    byte[] uid=new byte[8],seed=new byte[n],expected=new byte[8];
    in.readFully(uid);in.readFully(seed);in.readFully(expected);
    if(!Arrays.equals(expected,Isp571.derive(uid,seed)))throw new AssertionError(count);
    count++;
   }
  }
  if(count!=3100)throw new AssertionError();
  System.out.println("PASS: "+count+" DLL instruction-derived vectors");
 }
}
