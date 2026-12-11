package br.gov.agu.virgo_back.identidade.api;

import br.gov.agu.virgo_back.consulta.application.ValidarCredenciaisGateway;
import br.gov.agu.virgo_back.identidade.application.AutenticarService;
import br.gov.agu.virgo_back.identidade.domain.*;
import br.gov.agu.virgo_back.identidade.persistence.UsuarioRepository;
import br.gov.agu.virgo_back.identidade.session.CredenciaisJobStore;
import br.gov.agu.virgo_back.identidade.session.CredenciaisSessaoStore;
import br.gov.agu.virgo_back.shared.api.ApiExceptionHandler;
import br.gov.agu.virgo_back.shared.security.SecurityConfig;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.http.MediaType;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.json.JsonMapper;

import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringJUnitConfig(SessaoControllerTest.Config.class)
@WebAppConfiguration
class SessaoControllerTest {
    private static final Instant INICIO = Instant.parse("2026-11-18T12:00:00Z");
    private static final String LOGIN = "{\"idConsultante\":\"012.345.678-90\",\"senha\":\" senha-ficticia \"}";
    private final Usuario usuario = new Usuario(new IdConsultante("01234567890"), null, null, null,
            Perfil.COMUM, SituacaoUsuario.ATIVO, false, INICIO);
    private final AtomicReference<Instant> agora = new AtomicReference<>(INICIO);
    private final List<UUID> criadas = new ArrayList<>();
    @Autowired WebApplicationContext contexto;
    @Autowired FilterChainProxy filtros;
    @Autowired Clock clock;
    @Autowired UsuarioRepository usuarios;
    @Autowired ValidarCredenciaisGateway gateway;
    @Autowired CredenciaisSessaoStore sessoes;
    private MockMvc mvc;
    private Cookie csrfCookie;
    private String csrfToken;

    @BeforeEach
    void preparar() throws Exception {
        reset(clock, usuarios, gateway);
        when(clock.instant()).thenAnswer(_ -> agora.get());
        when(gateway.validar(any())).thenReturn(ValidarCredenciaisGateway.Resultado.VALIDAS);
        when(usuarios.criarSeAusente(eq(usuario.id()), any())).thenReturn(usuario);
        when(usuarios.buscarPorId(usuario.id())).thenReturn(Optional.of(usuario));
        mvc = MockMvcBuilders.webAppContextSetup(contexto).addFilters(filtros).build();
        renovarCsrf();
    }

    @AfterEach
    void limpar() { criadas.forEach(sessoes::encerrar); }

    private void renovarCsrf() throws Exception {
        var resultado = mvc.perform(get("/api/sessao/csrf").secure(true))
                .andExpect(status().isOk()).andExpect(jsonPath("$.headerName").value("X-XSRF-TOKEN"))
                .andExpect(header().string("Cache-Control", "no-cache, no-store, max-age=0, must-revalidate"))
                .andReturn();
        csrfCookie = resultado.getResponse().getCookie("__Host-VIRGO_CSRF");
        assertNotNull(csrfCookie);
        csrfToken = JsonMapper.builder().build().readTree(resultado.getResponse().getContentAsString()).get("token").asText();
        assertNull(resultado.getRequest().getSession(false));
    }

    private Cookie entrar() throws Exception {
        return guardar(mvc.perform(post("/api/sessao").secure(true).cookie(csrfCookie)
                .header("X-XSRF-TOKEN", csrfToken).contentType(MediaType.APPLICATION_JSON).content(LOGIN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.idConsultante").value(usuario.id().valor()))
                .andExpect(jsonPath("$.cadastroCompleto").value(false))
                .andExpect(jsonPath("$.senha").doesNotExist()).andExpect(jsonPath("$.id").doesNotExist())
                .andExpect(cookie().maxAge("__Host-VIRGO_CSRF", 0)).andReturn());
    }

    private Cookie guardar(MvcResult resultado) throws java.io.UnsupportedEncodingException {
        var cookie = resultado.getResponse().getCookie(SecurityConfig.COOKIE_SESSAO);
        assertNotNull(cookie);
        criadas.add(UUID.fromString(cookie.getValue()));
        assertTrue(cookie.isHttpOnly());
        assertTrue(cookie.getSecure());
        assertFalse(resultado.getResponse().getContentAsString().contains(cookie.getValue()));
        assertNull(resultado.getRequest().getSession(false));
        return cookie;
    }

    @Test
    void loginNormalizaCpfPreservaSenhaERetornaSessaoSemSegredos() throws Exception {
        var cookie = entrar();
        verify(gateway).validar(argThat(c -> c.login().equals(usuario.id()) && c.senha().equals(" senha-ficticia ")));
        mvc.perform(get("/api/sessao").cookie(cookie)).andExpect(status().isOk())
                .andExpect(jsonPath("$.perfil").value("COMUM")).andExpect(jsonPath("$.consultasAtivas").value(0));
        assertFalse(new SessaoController.LoginRequest("cpf", "segredo").toString().contains("segredo"));
        verifyNoMoreInteractions(gateway);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "null", "{", "{\"idConsultante\":\"invalido\",\"senha\":\"segredo\"}",
            "{\"idConsultante\":\"01234567890\",\"senha\":\"  \"}",
            "{\"idConsultante\":\"01234567890\",\"senha\":null}"})
    void entradaInvalidaNaoChamaPje(String body) throws Exception {
        mvc.perform(post("/api/sessao").cookie(csrfCookie).header("X-XSRF-TOKEN", csrfToken)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest()).andExpect(content().string(""))
                .andExpect(cookie().doesNotExist(SecurityConfig.COOKIE_SESSAO));
        verifyNoInteractions(gateway, usuarios);
    }

    @Test
    void falhasDeAutenticacaoNaoCriamSessaoNemRevelamMensagensInternas() throws Exception {
        for (var resultado : List.of(ValidarCredenciaisGateway.Resultado.INVALIDAS,
                ValidarCredenciaisGateway.Resultado.INDISPONIVEL, ValidarCredenciaisGateway.Resultado.RESPOSTA_INVALIDA)) {
            when(gateway.validar(any())).thenReturn(resultado);
            mvc.perform(post("/api/sessao").cookie(csrfCookie).header("X-XSRF-TOKEN", csrfToken)
                            .contentType(MediaType.APPLICATION_JSON).content(LOGIN))
                    .andExpect(status().is(resultado == ValidarCredenciaisGateway.Resultado.INVALIDAS ? 401 : 503))
                    .andExpect(content().string("")).andExpect(cookie().doesNotExist(SecurityConfig.COOKIE_SESSAO));
        }
        verifyNoInteractions(usuarios);
        when(gateway.validar(any())).thenThrow(new RuntimeException("senha-ficticia"));
        mvc.perform(post("/api/sessao").cookie(csrfCookie).header("X-XSRF-TOKEN", csrfToken)
                        .contentType(MediaType.APPLICATION_JSON).content(LOGIN))
                .andExpect(status().isInternalServerError()).andExpect(content().string(""));
    }

    @Test
    void loginDeUsuarioInativoNaoEmiteCookie() throws Exception {
        when(usuarios.criarSeAusente(eq(usuario.id()), any())).thenReturn(new Usuario(usuario.id(), null, null,
                null, Perfil.COMUM, SituacaoUsuario.INATIVO, false, INICIO));
        mvc.perform(post("/api/sessao").cookie(csrfCookie).header("X-XSRF-TOKEN", csrfToken)
                        .contentType(MediaType.APPLICATION_JSON).content(LOGIN))
                .andExpect(status().isUnauthorized()).andExpect(cookie().doesNotExist(SecurityConfig.COOKIE_SESSAO));
    }

    @Test
    void apenasAtividadeExplicitaRenovaPrazo() throws Exception {
        var cookie = entrar();
        renovarCsrf();
        agora.set(INICIO.plusSeconds(3540));
        mvc.perform(get("/api/sessao").cookie(cookie)).andExpect(status().isOk());
        assertEquals(INICIO, sessoes.buscar(UUID.fromString(cookie.getValue())).orElseThrow().ultimaAtividade());
        mvc.perform(post("/api/sessao/atividade").cookie(cookie, csrfCookie).header("X-XSRF-TOKEN", csrfToken))
                .andExpect(status().isNoContent());
        agora.set(INICIO.plusSeconds(3600));
        mvc.perform(get("/api/sessao").cookie(cookie)).andExpect(status().isOk());
        agora.set(INICIO.plusSeconds(7140));
        mvc.perform(post("/api/sessao/atividade").cookie(cookie, csrfCookie).header("X-XSRF-TOKEN", csrfToken))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void logoutRemoveCookiesMasPreservaJob() throws Exception {
        var cookie = entrar();
        renovarCsrf();
        try (var reserva = sessoes.reservarJob(UUID.fromString(cookie.getValue()), UUID.randomUUID(), new CredenciaisJobStore())) {
            mvc.perform(delete("/api/sessao").cookie(cookie, csrfCookie).header("X-XSRF-TOKEN", csrfToken))
                    .andExpect(status().isNoContent()).andExpect(cookie().maxAge(SecurityConfig.COOKIE_SESSAO, 0))
                    .andExpect(cookie().maxAge("__Host-VIRGO_CSRF", 0));
            assertEquals(usuario.id(), reserva.credenciais().login());
            mvc.perform(get("/api/sessao").cookie(cookie)).andExpect(status().isUnauthorized());
        }
    }

    @Test
    void novoLoginTrocaSessaoSemInterromperJobAnterior() throws Exception {
        var antiga = entrar();
        renovarCsrf();
        try (var reserva = sessoes.reservarJob(UUID.fromString(antiga.getValue()), UUID.randomUUID(), new CredenciaisJobStore())) {
            var nova = guardar(mvc.perform(post("/api/sessao").cookie(antiga, csrfCookie)
                            .header("X-XSRF-TOKEN", csrfToken).contentType(MediaType.APPLICATION_JSON).content(LOGIN))
                    .andExpect(status().isOk()).andReturn());
            assertNotEquals(antiga.getValue(), nova.getValue());
            assertEquals(usuario.id(), reserva.credenciais().login());
            mvc.perform(get("/api/sessao").cookie(antiga)).andExpect(status().isUnauthorized());
            mvc.perform(get("/api/sessao").cookie(nova)).andExpect(status().isOk());
        }
    }

    @Test
    void loginFalhoPreservaSessaoAnterior() throws Exception {
        var antiga = entrar();
        renovarCsrf();
        when(gateway.validar(any())).thenReturn(ValidarCredenciaisGateway.Resultado.INVALIDAS);
        mvc.perform(post("/api/sessao").cookie(antiga, csrfCookie).header("X-XSRF-TOKEN", csrfToken)
                        .contentType(MediaType.APPLICATION_JSON).content(LOGIN))
                .andExpect(status().isUnauthorized()).andExpect(cookie().doesNotExist(SecurityConfig.COOKIE_SESSAO));
        mvc.perform(get("/api/sessao").cookie(antiga)).andExpect(status().isOk());
    }

    @Test
    void csrfObrigatorioERenovadoDepoisDoLogin() throws Exception {
        mvc.perform(post("/api/sessao").contentType(MediaType.APPLICATION_JSON).content(LOGIN))
                .andExpect(status().isForbidden());
        verifyNoInteractions(gateway);
        var cookie = entrar();
        var anterior = csrfToken;
        renovarCsrf();
        mvc.perform(delete("/api/sessao").cookie(cookie, csrfCookie).header("X-XSRF-TOKEN", anterior))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/sessao").cookie(cookie)).andExpect(status().isForbidden());
        mvc.perform(post("/api/sessao/atividade").cookie(cookie)).andExpect(status().isForbidden());
        assertTrue(sessoes.buscar(UUID.fromString(cookie.getValue())).isPresent());
    }

    @Configuration
    @EnableWebMvc
    @Import({SecurityConfig.class, SessaoController.class, ApiExceptionHandler.class})
    static class Config {
        @Bean Clock clock() { return mock(Clock.class); }
        @Bean UsuarioRepository usuarios() { return mock(UsuarioRepository.class); }
        @Bean ValidarCredenciaisGateway gateway() { return mock(ValidarCredenciaisGateway.class); }
        @Bean CredenciaisSessaoStore sessoes(Clock clock) { return new CredenciaisSessaoStore(clock); }
        @Bean AutenticarService autenticacao(ValidarCredenciaisGateway gateway, UsuarioRepository usuarios,
                                           Clock clock, CredenciaisSessaoStore sessoes) {
            return new AutenticarService(gateway, usuarios, clock, sessoes);
        }
    }
}
