package io.floci.aws.services.s3vectors;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The examples of Porter's paper, step by step, and words that pass through several steps. */
class S3VectorsEnglishStemmerTest {

    @ParameterizedTest
    @CsvSource({
            "caresses,caress", "ponies,poni", "ties,ti", "caress,caress", "cats,cat",
            "feed,feed", "agreed,agre", "plastered,plaster", "bled,bled", "motoring,motor", "sing,sing",
            "conflated,conflat", "troubled,troubl", "sized,size", "hopping,hop", "tanned,tan", "falling,fall",
            "hissing,hiss", "fizzed,fizz", "failing,fail", "filing,file",
            "happy,happi", "sky,sky",
            "relational,relat", "conditional,condit", "rational,ration", "valency,valenc", "digitizer,digit",
            "conformably,conform", "radically,radic", "differently,differ", "vilely,vile", "analogously,analog",
            "vietnamization,vietnam", "predication,predic", "operator,oper", "feudalism,feudal",
            "decisiveness,decis", "hopefulness,hope", "callousness,callous", "formality,formal",
            "sensitivity,sensit", "sensibility,sensibl",
            "triplicate,triplic", "formative,form", "formalize,formal", "electricity,electr", "electrical,electr",
            "hopeful,hope", "goodness,good",
            "revival,reviv", "allowance,allow", "inference,infer", "airliner,airlin", "gyroscopic,gyroscop",
            "adjustable,adjust", "defensible,defens", "irritant,irrit", "replacement,replac", "adjustment,adjust",
            "dependent,depend", "adoption,adopt", "homologous,homolog", "communism,commun", "activate,activ",
            "angularity,angular", "effective,effect", "bowdlerize,bowdler",
            "probate,probat", "rate,rate", "cease,ceas", "controlling,control", "rolling,roll",
            "running,run", "runs,run", "generalizations,gener", "oscillators,oscil", "maintenance,mainten",
            "controller,control", "is,is", "by,by"
    })
    void stemsAsThePorterAlgorithmDoes(String word, String stem) {
        assertEquals(stem, S3VectorsEnglishStemmer.stem(word));
    }
}
