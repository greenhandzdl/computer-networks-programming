package util;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;

/**
 * 实验四：UDP 套接字编程
 * Translate —— 对象序列化 / 反序列化工具类
 *
 * 参考 QQ 示例项目 cn.edu.ldu.util.Translate 的设计，把原先散落在
 * ChatServer（send / handlePacket）与 ChatClient（send / receive）中
 * 重复的 ObjectOutputStream / ObjectInputStream 代码抽取为可复用的静态方法。
 *
 * 与示例项目的差异：示例项目在序列化失败时静默吞掉异常；
 * 此处改为向上抛出，由调用方决定如何处理，更利于定位问题。
 */
public final class Translate {

    private Translate() {
        // 工具类，禁止实例化
    }

    /**
     * 将对象序列化为字节数组（用于塞进 DatagramPacket 发送）。
     *
     * @param obj 待序列化的对象
     * @return 序列化后的字节数组
     * @throws IOException 序列化失败时抛出
     */
    public static byte[] toBytes(Object obj) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        // try-with-resources 确保 ObjectOutputStream 关闭（关闭即 flush，数据完整写入底层流）
        try (ObjectOutputStream oos = new ObjectOutputStream(bos)) {
            oos.writeObject(obj);
        }
        return bos.toByteArray();
    }

    /**
     * 将字节数组反序列化为对象。
     *
     * @param data 字节数组
     * @return 反序列化后的对象
     * @throws IOException            读取失败时抛出
     * @throws ClassNotFoundException 序列化对象的类不存在时抛出
     */
    public static Object fromBytes(byte[] data) throws IOException, ClassNotFoundException {
        // try-with-resources 确保 ObjectInputStream 使用后即关闭
        try (ObjectInputStream ois = new ObjectInputStream(new ByteArrayInputStream(data))) {
            return ois.readObject();
        }
    }
}
