package io.mangoo.routing;

import com.google.common.net.MediaType;
import io.mangoo.TestExtension;
import io.undertow.util.Headers;
import io.undertow.util.HttpString;
import io.undertow.util.StatusCodes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrowsExactly;

@ExtendWith({TestExtension.class})
class ResponseTest {
    
    @Test
    void testAndContent() {
        //given
        Response response = new Response();
        
        //when
        response.render("foo", null);
        response.render("foo2", "bar");
        
        //then
        assertThat(response.getContent().get("foo"), equalTo(null));
        assertThat(response.getContent().get("foo2"), equalTo("bar"));
    }
    
    @Test
    void testWithOk() {
        //given
        Response response = Response.ok();
        
        //then
        assertThat(response.getStatusCode(), equalTo(StatusCodes.OK));
    }

    @Test
    void testWithInternalServerError() {
        //given
        Response response = Response.internalServerError();

        //then
        assertThat(response.getStatusCode(), equalTo(StatusCodes.INTERNAL_SERVER_ERROR));
    }

    @Test
    void testGetHeader() {
        //given
        Response response = Response.ok().header("foo", "bar");

        //then
        assertThat(response.getHeader(new HttpString("foo")), equalTo("bar"));
    }
    
    @Test
    void testWithNotFound() {
        //given
        Response response = Response.notFound();
        
        //then
        assertThat(response.getStatusCode(), equalTo(StatusCodes.NOT_FOUND));
    }
    
    @Test
    void testWithForbidden() {
        //given
        Response response = Response.forbidden();
       
        //then
        assertThat(response.getStatusCode(), equalTo(StatusCodes.FORBIDDEN));
    }
    
    @Test
    void testWithUnauthorized() {
        //given
        Response response = Response.unauthorized();
        
        //then
        assertThat(response.getStatusCode(), equalTo(StatusCodes.UNAUTHORIZED));
    }
    
    @Test
    void testWithBadRequest() {
        //given
        Response response = Response.badRequest();
        
        //then
        assertThat(response.getStatusCode(), equalTo(StatusCodes.BAD_REQUEST));
    }

    @Test
    void testWithAccepted() {
        //given
        Response response = Response.accepted();

        //then
        assertThat(response.getStatusCode(), equalTo(StatusCodes.ACCEPTED));
    }

    @Test
    void testWithCreated() {
        //given
        Response response = Response.created();
        
        //then
        assertThat(response.getStatusCode(), equalTo(StatusCodes.CREATED));
    }
    
    @Test
    void testStatusCode() {
        //given
        Response response = Response.status(305);
        
        //then
        assertThat(response.getStatusCode(), equalTo(305));
    }
    
    @Test
    void testWithRedirect() {
        //given
        Response response = Response.redirect("/foo");
        
        //then
        assertThat(response.getStatusCode(), equalTo(200));
        assertThat(response.isRendered(), equalTo(false));
        assertThat(response.isRedirect(), equalTo(true));
        assertThat(response.getRedirectTo(), equalTo("/foo"));
    }
    
    @Test
    void testAndTemplate() {
        //given
        Response response = Response.ok();
        
        //when
        response.template("mytemplate/foo.ftl");
        
        //then
        assertThat(response.getTemplate(), equalTo("mytemplate/foo.ftl"));
    }
    
    @Test
    void testAndContentTypes() {
        //given
        Response response = Response.ok();
        
        //when
        response.contentType("application/json");
        
        //then
        assertThat(response.getContentType(), equalTo("application/json"));
    }

    @Test
    void testAndHtmlBody() {
        //given
        Response response = Response.ok();
        
        //when
        response.bodyHtml("This is a Body! Remember: Winter is coming!");
        
        //then
        assertThat(response.getBody(), equalTo("This is a Body! Remember: Winter is coming!"));
    }
    
    @Test
    void testAndJsonBody() {
        //given
        Response response = Response.ok();
        
        //when
        response.bodyJson(List.of("foo", "bar"));
        
        //then
        assertThat(response.getContentType(), equalTo(MediaType.JSON_UTF_8.withoutParameters().toString()));
        assertThat(response.isRendered(), equalTo(false));
        assertThat(response.getBody(), equalTo("[\"foo\",\"bar\"]"));
        assertArrayEquals("[\"foo\",\"bar\"]".getBytes(StandardCharsets.UTF_8), response.getJsonBytes());
    }

    @Test
    void testTextBodyClearsJsonBytes() {
        //when
        Response response = Response.ok().bodyJson(List.of("a")).bodyText("plain");

        //then
        assertThat(response.getBody(), equalTo("plain"));
        assertThat(response.getJsonBytes(), nullValue());
    }

    @Test
    void testAndTextBody() throws IOException {
        //given
        Response response = Response.ok();
        
        //when
        response.bodyText("This is a text body!");
        
        //then
        assertThat(response.isRendered(), equalTo(false));
        assertThat(response.getBody(), equalTo("This is a text body!"));
        assertThat(response.getContentType(), equalTo(MediaType.PLAIN_TEXT_UTF_8.withoutParameters().toString()));
    }
    
    @Test
    void testAndEmptyBody() throws IOException {
        //given
        Response response = Response.ok();

        //then
        assertThat(response.isRendered(), equalTo(false));
        assertThat(response.getBody(), equalTo(""));
        assertThat(response.getContentType(), equalTo(MediaType.PLAIN_TEXT_UTF_8.withoutParameters().toString()));
    }
    
    @Test
    void testAndHeader() throws IOException {
        //given
        Response response = Response.ok();
        
        //when
        response.header("gzip", "true");
        
        //then
        assertThat(response.getHeaders().get(Headers.GZIP), equalTo("true"));
    }

    @Test
    void testInvalidStatusCode() {
        //when
        assertThrowsExactly(IllegalArgumentException.class, () -> Response.status(99));
        assertThrowsExactly(IllegalArgumentException.class, () -> Response.status(600));
    }

    @Test
    void testContentType() {
        //given
        String contentType = "application/json";

        //when
        Response response = Response.status(200, contentType);

        //then
        assertThat(response.getStatusCode(), equalTo(200));
        assertThat(response.getContentType(), equalTo(contentType));
    }
    
    @Test
    void testAndUnrenderedHtml() {
        //given
        Response response = Response.ok().bodyHtml("");

        //then
        assertThat(response.isRendered(), equalTo(false));
    }

    @Test
    void testHtmlBytesRoundTrip() {
        //given
        byte[] html = "Größe".getBytes(StandardCharsets.UTF_8);

        //when
        Response response = Response.ok().bodyHtml(html);

        //then
        assertThat(response.getBody(), equalTo("Größe"));
        assertArrayEquals(html, response.getHtmlBytes());
        assertThat(response.getContentType(), equalTo(MediaType.HTML_UTF_8.withoutParameters().toString()));
    }

    @Test
    void testTextBodyClearsHtmlBytes() {
        //when
        Response response = Response.ok().bodyHtml("ä".getBytes(StandardCharsets.UTF_8)).bodyText("plain");

        //then
        assertThat(response.getBody(), equalTo("plain"));
        assertThat(response.getHtmlBytes(), nullValue());
    }

    @Test
    void testAndFileBody() {
        //given
        Path path = Path.of("/does/not/have/to/exist/archive.zip");

        //when
        Response response = Response.ok().bodyFile(path);

        //then
        assertThat(response.isFile(), equalTo(true));
        assertThat(response.getFileBody(), equalTo(path));
        assertThat(response.isBinary(), equalTo(false));
        assertThat(response.isRendered(), equalTo(false));
    }

    @Test
    void testLatestBodyReplacesThePreviousOne() {
        Path path = Path.of("/does/not/have/to/exist/archive.zip");

        Response fileThenBinary = Response.ok().bodyFile(path).bodyBinary(new byte[] {1});
        assertThat(fileThenBinary.isFile(), equalTo(false));
        assertThat(fileThenBinary.getFileBody(), nullValue());
        assertThat(fileThenBinary.isBinary(), equalTo(true));

        Response binaryThenText = Response.ok().bodyBinary(new byte[] {1}).bodyText("plain");
        assertThat(binaryThenText.isBinary(), equalTo(false));
        assertThat(binaryThenText.getBinaryBody(), nullValue());
        assertThat(binaryThenText.getBody(), equalTo("plain"));

        Response redirectThenFile = Response.redirect("/gone").bodyFile(path);
        assertThat(redirectThenFile.isRedirect(), equalTo(false));
        assertThat(redirectThenFile.getRedirectTo(), nullValue());
        assertThat(redirectThenFile.isFile(), equalTo(true));

        Response fileThenRender = Response.ok().bodyFile(path).render();
        assertThat(fileThenRender.isFile(), equalTo(false));
        assertThat(fileThenRender.isRendered(), equalTo(true));
    }

    @Test
    void testAndFileBodyWithNull() {
        //given
        Response response = Response.ok();

        //then
        assertThrowsExactly(NullPointerException.class, () -> response.bodyFile(null));
    }
}