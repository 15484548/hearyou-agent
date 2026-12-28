package com.hearyou.persistence;

import com.hearyou.security.AesEncryptor;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * MyBatis TypeHandler for transparent AES-256-GCM encryption/decryption of sensitive columns ONLY
 * (explicitly bound via @TableField(typeHandler = AesStringTypeHandler.class) on content_encrypted & summary_encrypted).
 * Intentionally NOT a Spring @Component so MyBatis does not register it globally for all String columns.
 */
public class AesStringTypeHandler extends BaseTypeHandler<String> {

    private static volatile AesEncryptor aesEncryptor;

    public static void bindEncryptor(AesEncryptor encryptor) {
        aesEncryptor = encryptor;
    }

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, String parameter, JdbcType jdbcType) throws SQLException {
        ps.setString(i, aesEncryptor != null ? aesEncryptor.encrypt(parameter) : parameter);
    }

    @Override
    public String getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return decryptIfPossible(rs.getString(columnName));
    }

    @Override
    public String getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return decryptIfPossible(rs.getString(columnIndex));
    }

    @Override
    public String getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        return decryptIfPossible(cs.getString(columnIndex));
    }

    private String decryptIfPossible(String value) {
        if (value == null || aesEncryptor == null) {
            return value;
        }
        return aesEncryptor.decrypt(value);
    }
}
