import dev.nxkoo.blood.ByteSliceWorkspace;
import java.lang.foreign.MemorySegment;

/** Separate opt-in lane; same adapter shape as the ordinary call benchmark. */
public final class WorkspaceBufferProbe {
    public static void main(String[] args)throws Throwable{
        BufferProbe.execute(args,capacity->new BufferProbe.Calls(){
            private final ByteSliceWorkspace workspace=new ByteSliceWorkspace(capacity);
            @Override public BufferProbe.BorrowCall open(){
                var call=workspace.open();
                return new BufferProbe.BorrowCall(){
                    public MemorySegment borrow(byte[] array,boolean mutable){return call.borrow(array,mutable);}
                    public MemorySegment borrow(MemorySegment segment,boolean mutable){return call.borrow(segment,mutable);}
                    public void commit(){call.commit();}
                    public void close(){call.close();}
                };
            }
            @Override public void close(){workspace.close();}
        });
    }
}
