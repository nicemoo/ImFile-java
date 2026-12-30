package imfile;

import org.eclipse.swt.dnd.ByteArrayTransfer;
import org.eclipse.swt.dnd.TransferData;

/**
 * 압축파일 안의 항목을 끌 때 쓰는 형식. 실제로 있는 파일이 아니라서 다른 프로그램이 받지 못하도록
 * 파일 형식을 쓰지 않는다. 내용은 보내지 않으며, 놓는 쪽은 FileView가 기억한 항목을 쓴다.
 */
final class ArchiveTransfer extends ByteArrayTransfer {
    private static final ArchiveTransfer INSTANCE = new ArchiveTransfer();
    private static final String NAME = "application/x-imfile-archive";
    private static final int ID = registerType(NAME);

    private ArchiveTransfer() {}

    static ArchiveTransfer getInstance() {
        return INSTANCE;
    }

    @Override
    protected int[] getTypeIds() {
        return new int[] {ID};
    }

    @Override
    protected String[] getTypeNames() {
        return new String[] {NAME};
    }

    @Override
    public void javaToNative(Object object, TransferData transferData) {
        super.javaToNative(new byte[] {1}, transferData);
    }
}
