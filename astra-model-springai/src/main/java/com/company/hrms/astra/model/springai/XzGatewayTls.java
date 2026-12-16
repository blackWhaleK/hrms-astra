package com.company.hrms.astra.model.springai;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;
import java.net.Socket;
import java.net.http.HttpClient;
import java.security.GeneralSecurityException;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Map;

/** 仅供显式选择跳过校验的公司内客户端使用，不更改默认信任链和其他连接的主机名策略。 */
final class XzGatewayTls extends X509ExtendedTrustManager {
    static void configure(HttpClient.Builder client) {
        try {
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, new TrustManager[]{new XzGatewayTls()}, null);
            var parameters = new SSLParameters();
            parameters.setEndpointIdentificationAlgorithm("");
            client.sslContext(context).sslParameters(parameters);
        } catch (GeneralSecurityException cause) {
            throw new AstraException(ErrorCode.E_SEAM_MISSING, "公司内网关 TLS 初始化失败", Map.of(), cause);
        }
    }

    // JDK HttpClient 可在引擎上重设 HTTPS 标识算法。扩展信任管理器避免默认包装器再次校验主机名。
    @Override public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine) { }
    @Override public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) { }
    @Override public void checkServerTrusted(X509Certificate[] chain, String authType) { }
    @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
        throw new CertificateException("仅限网关出站调用");
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket) throws CertificateException {
        checkClientTrusted(chain, authType);
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine) throws CertificateException {
        checkClientTrusted(chain, authType);
    }
}
