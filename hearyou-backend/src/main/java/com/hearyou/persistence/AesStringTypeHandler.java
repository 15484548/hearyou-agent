package com.hearyou.persistence;

import com.hearyou.security.AesEncryptor;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.springframework.beans.BeansException;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.stereotype.Component;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * MyBatis TypeHandler for transparent AES-256-GCM encryption/decryption of sensitive columns
 * (chat_record.content_encrypted, crisis_ticket.summary_encrypted).
 */
@Component
public class AesStringTypeHandler extends BaseTypeHandler<String> implements ApplicationContextAware {

    private static AesEncryptor aesEncryptor;

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
        aesEncryptor = applicationContext.getBean(AesEncryptor.class);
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
